package tunnel

import (
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

type ActiveProxy struct {
	Name  string `json:"name"`
	Delay uint16 `json:"delay"`
}

func QueryActiveProxy() *ActiveProxy {
	if tunnel.Status() != tunnel.Running || tunnel.Mode() == tunnel.Direct {
		return nil
	}
	return activeProxy(statistic.DefaultManager, tunnel.Proxies(), tunnel.Providers())
}

// Rule mode can use several nodes at once. Report the newest open proxy
// connection's leaf, without touching selectors or starting health checks.
func activeProxy(manager *statistic.Manager, proxies map[string]C.Proxy, providers map[string]provider.ProxyProvider) *ActiveProxy {
	var newest *statistic.TrackerInfo
	manager.Range(func(c statistic.Tracker) bool {
		info := c.Info()
		if newest != nil && !info.Start.After(newest.Start) {
			return true
		}
		if info.Metadata != nil && info.Metadata.Type == C.INNER {
			return true
		}
		name := info.Chain.Last()
		if name == "" || (info.ProviderChain.Last() == "" && !isNode(proxies[name])) {
			return true
		}
		newest = info
		return true
	})
	if newest == nil {
		return nil
	}

	name := newest.Chain.Last()
	node := proxies[name]
	// Provider node names may overlap. Only search the winning connection's provider.
	if key := newest.ProviderChain.Last(); key != "" {
		node = nil
		if p := providers[key]; p != nil {
			for _, candidate := range p.Proxies() {
				if candidate.Name() == name {
					node = candidate
					break
				}
			}
		}
	}
	if !isNode(node) {
		return nil
	}

	result := &ActiveProxy{Name: name}
	history := node.DelayHistory()
	if len(history) > 0 {
		if delay := history[len(history)-1].Delay; delay != 0xffff {
			result.Delay = delay
		}
	}
	return result
}

func isNode(p C.Proxy) bool {
	if p == nil {
		return false
	}
	switch p.Type() {
	case C.Direct, C.Compatible, C.Reject, C.RejectDrop, C.Pass, C.PassRule, C.Rematch, C.Dns:
		return false
	}
	return true
}
