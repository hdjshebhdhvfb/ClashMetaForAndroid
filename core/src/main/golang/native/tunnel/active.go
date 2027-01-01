package tunnel

import (
	"sync"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/adapter/provider"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

type ActiveProxy struct {
	Name  string `json:"name"`
	Delay uint16 `json:"delay"`
}

var recentConnection connectionSample

func QueryActiveProxy() *ActiveProxy {
	if tunnel.Status() != tunnel.Running {
		return nil
	}
	return recentConnection.query(tunnel.Mode(), tunnel.Rules(), tunnel.Proxies(), tunnel.Providers(), statistic.DefaultManager)
}

func (s *connectionSample) query(mode tunnel.TunnelMode, rules []C.Rule, proxies map[string]C.Proxy,
	providers map[string]P.ProxyProvider, manager *statistic.Manager) *ActiveProxy {
	var node C.Proxy
	switch mode {
	case tunnel.Global:
		node = unwrap(proxies["GLOBAL"])
	case tunnel.Rule:
		if n := len(rules); n > 0 && rules[n-1].RuleType() == C.MATCH {
			node = unwrap(proxies[rules[n-1].Adapter()])
		}
	default:
		return nil
	}

	// Prefer the selected node over old connections. A load balancer has no
	// single selection, so only accept a connection through that group.
	if node != nil && node.Type() == C.LoadBalance {
		info := s.connection(manager, proxies, node.Name())
		node = connectedNode(info, proxies, providers)
	} else if mode == tunnel.Rule && !isNode(node) {
		// Profiles ending in MATCH,DIRECT can still have proxy rules. Prefer
		// their actual route over an unrelated group's default selection.
		info := s.connection(manager, proxies, "")
		node = connectedNode(info, proxies, providers)
		if node == nil {
			node = idleSelection(providers[provider.ReservedName])
		}
	}
	if !isNode(node) {
		return nil
	}
	return &ActiveProxy{Name: node.Name(), Delay: latestDelay(node)}
}

func connectedNode(info *statistic.TrackerInfo, proxies map[string]C.Proxy, providers map[string]P.ProxyProvider) C.Proxy {
	if info == nil {
		return nil
	}
	// Chains start at the leaf. Re-read each selection from the outside in
	// so an old connection cannot mask a switch, even between samples.
	for i := len(info.Chain) - 1; i > 0; i-- {
		p := unwrap(proxies[info.Chain[i]])
		if p == nil {
			continue
		}
		if p.Type() != C.LoadBalance {
			return p
		}
		if !containsGroup(info.Chain, p.Name()) {
			return nil
		}
	}
	name := info.Chain.Last()
	if key := info.ProviderChain.Last(); key != "" {
		if p := providers[key]; p != nil {
			for _, candidate := range p.Proxies() {
				if candidate.Name() == name {
					return candidate
				}
			}
		}
		return nil
	}
	return proxies[name]
}

func idleSelection(ordered P.ProxyProvider) C.Proxy {
	if ordered == nil {
		return nil
	}
	var auto C.Proxy
	for _, p := range ordered.Proxies() {
		if p.Name() == "GLOBAL" {
			continue
		}
		group, ok := p.Adapter().(outboundgroup.ProxyGroup)
		if !ok || group.Hidden() {
			continue
		}
		if p.Type() == C.Selector {
			if node := unwrap(p); isNode(node) {
				return node
			}
		} else if auto == nil {
			auto = p
		}
	}
	return unwrap(auto)
}

// Unwrap only deterministic groups. LoadBalance needs real request metadata.
// Passing false keeps lazy health checks dormant, just like the proxy screen.
func unwrap(p C.Proxy) C.Proxy {
	for depth := 0; p != nil && depth < 32; depth++ {
		switch p.Type() {
		case C.Selector, C.URLTest, C.Fallback:
			p = p.Unwrap(nil, false)
		default:
			return p
		}
	}
	return nil
}

// Keep just a tracker ID between scans. Never retain the remote address,
// connection metadata or a proxy from an old configuration.
type connectionSample struct {
	mu        sync.Mutex
	group, id string
	checked   time.Time
}

func (s *connectionSample) connection(manager *statistic.Manager, proxies map[string]C.Proxy, group string) *statistic.TrackerInfo {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.group == group && time.Since(s.checked) < 5*time.Second {
		if c := manager.Get(s.id); c != nil {
			return c.Info()
		}
		return nil
	}
	s.checked, s.group, s.id = time.Now(), group, ""
	var newest *statistic.TrackerInfo
	manager.Range(func(c statistic.Tracker) bool {
		info := c.Info()
		if newest != nil && !info.Start.After(newest.Start) {
			return true
		}
		if info.Metadata != nil && info.Metadata.Type == C.INNER {
			return true
		}
		if group != "" && !containsGroup(info.Chain, group) {
			return true
		}
		name := info.Chain.Last()
		if name == "" || (info.ProviderChain.Last() == "" && !isNode(proxies[name])) {
			return true
		}
		newest, s.id = info, c.ID()
		return true
	})
	return newest
}

func containsGroup(chain C.Chain, group string) bool {
	for _, name := range chain {
		if name == group {
			return true
		}
	}
	return false
}

// The per-URL records include expected-status failures. A failed test must
// replace a previous success, even when another URL still has a valid delay.
func latestDelay(p C.Proxy) uint16 {
	var latest C.DelayHistory
	found := false
	for _, state := range p.ExtraDelayHistories() {
		if n := len(state.History); n > 0 {
			last := state.History[n-1]
			if !found || last.Time.After(latest.Time) {
				latest, found = last, true
			}
		}
	}
	if !found {
		if history := p.DelayHistory(); len(history) > 0 {
			latest = history[len(history)-1]
		}
	}
	if latest.Delay == 0xffff {
		return 0
	}
	return latest.Delay
}

func isNode(p C.Proxy) bool {
	if p == nil {
		return false
	}
	switch p.Type() {
	case C.Direct, C.Compatible, C.Reject, C.RejectDrop, C.Pass, C.PassRule, C.Rematch, C.Dns,
		C.Selector, C.URLTest, C.Fallback, C.LoadBalance, C.Relay:
		return false
	}
	return true
}
