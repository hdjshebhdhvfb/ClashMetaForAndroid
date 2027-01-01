package tunnel

import (
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	providers "github.com/metacubex/mihomo/adapter/provider"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/rules/common"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

type testTracker struct {
	statistic.Tracker
	info *statistic.TrackerInfo
}

func (t testTracker) ID() string                   { return t.info.Start.String() }
func (t testTracker) Info() *statistic.TrackerInfo { return t.info }

type testNode struct {
	C.Proxy
	name    string
	kind    C.AdapterType
	history []C.DelayHistory
	extra   map[string]C.ProxyState
}

func (p testNode) Name() string                   { return p.name }
func (p testNode) Type() C.AdapterType            { return p.kind }
func (p testNode) DelayHistory() []C.DelayHistory { return p.history }

func (p testNode) ExtraDelayHistories() map[string]C.ProxyState { return p.extra }

type testProvider struct {
	provider.ProxyProvider
	nodes []C.Proxy
}

func (p testProvider) Proxies() []C.Proxy { return p.nodes }
func (p testProvider) Version() uint32    { return 1 }

func activeProxy(manager *statistic.Manager, proxies map[string]C.Proxy, ps map[string]provider.ProxyProvider) *ActiveProxy {
	var sample connectionSample
	return sample.query(tunnel.Rule, nil, proxies, ps, manager)
}

func TestActiveProxySelectsNewestOpenNode(t *testing.T) {
	manager := &statistic.Manager{}
	proxies := map[string]C.Proxy{
		"local": testNode{kind: C.Direct},
		"A":     testNode{name: "A", kind: C.Http},
		"B":     testNode{name: "B", kind: C.Vmess, history: []C.DelayHistory{{Delay: 89}, {Delay: 42}}},
	}
	trackers := []testTracker{
		{info: &statistic.TrackerInfo{Start: time.Unix(1, 0), Chain: C.Chain{"A"}}},
		{info: &statistic.TrackerInfo{Start: time.Unix(2, 0), Chain: C.Chain{"B", "auto", "group"}}},
		{info: &statistic.TrackerInfo{Start: time.Unix(3, 0), Chain: C.Chain{"local"}}},
		{info: &statistic.TrackerInfo{Start: time.Unix(4, 0), Chain: C.Chain{"A"}, Metadata: &C.Metadata{Type: C.INNER}}},
		{info: &statistic.TrackerInfo{Start: time.Unix(5, 0)}},
	}
	for _, tracker := range trackers {
		manager.Join(tracker)
	}
	if got := activeProxy(manager, proxies, nil); got == nil || got.Name != "B" || got.Delay != 42 {
		t.Fatalf("expected B at 42 ms, got %+v", got)
	}
	manager.Leave(trackers[1])
	if got := activeProxy(manager, proxies, nil); got == nil || got.Name != "A" || got.Delay != 0 {
		t.Fatalf("expected A without a measurement, got %+v", got)
	}
	manager.Leave(trackers[0])
	if got := activeProxy(manager, proxies, nil); got != nil {
		t.Fatalf("no proxied connection, got %+v", got)
	}
}

func TestActiveProxyUsesMatchingProvider(t *testing.T) {
	manager := &statistic.Manager{}
	manager.Join(testTracker{info: &statistic.TrackerInfo{
		Chain: C.Chain{"node", "auto"}, ProviderChain: C.Chain{"source", ""},
	}})
	proxies := map[string]C.Proxy{"node": testNode{kind: C.Http, history: []C.DelayHistory{{Delay: 12}}}}
	for _, delay := range []uint16{0, 0xffff, 66} {
		node := testNode{name: "node", kind: C.Trojan, history: []C.DelayHistory{{Delay: 99}, {Delay: delay}}}
		providers := map[string]provider.ProxyProvider{"source": testProvider{nodes: []C.Proxy{node}}}
		want := delay
		if delay == 0xffff {
			want = 0
		}
		if got := activeProxy(manager, proxies, providers); got == nil || got.Name != "node" || got.Delay != want {
			t.Fatalf("expected provider delay %d, got %+v", want, got)
		}
	}
	if got := activeProxy(manager, proxies, nil); got != nil {
		t.Fatalf("provider removed, got %+v", got)
	}
}

func TestLatestDelayUsesMostRecentURLResult(t *testing.T) {
	p := testNode{
		history: []C.DelayHistory{{Delay: 99}},
		extra: map[string]C.ProxyState{
			"old":    {Alive: true, History: []C.DelayHistory{{Time: time.Unix(1, 0), Delay: 32}}},
			"failed": {History: []C.DelayHistory{{Time: time.Unix(2, 0), Delay: 0}}},
		},
	}
	if got := latestDelay(p); got != 0 {
		t.Fatalf("failed expected-status must override unchecked delay, got %d", got)
	}
	p.extra["new"] = C.ProxyState{Alive: true, History: []C.DelayHistory{{Time: time.Unix(3, 0), Delay: 81}}}
	if got := latestDelay(p); got != 81 {
		t.Fatalf("most recent URL should win, got %d", got)
	}
}

func TestSelectedNodeSurvivesIdleAndChangesImmediately(t *testing.T) {
	// Real Mihomo adapters, including a leaf that only exists inside the provider.
	a := adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: "A", Type: C.Http}))
	b := adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: "B", Type: C.Trojan}))
	direct := adapter.NewProxy(outbound.NewDirect())
	selector, err := outboundgroup.NewSelector(outboundgroup.GroupCommonOption{Name: "pick"}, outboundgroup.SelectorOption{}, direct, []provider.ProxyProvider{testProvider{nodes: []C.Proxy{a, b, direct}}})
	if err != nil {
		t.Fatal(err)
	}
	pick := adapter.NewProxy(selector)
	auto, err := outboundgroup.NewURLTest(outboundgroup.GroupCommonOption{Name: "auto"}, outboundgroup.URLTestOption{}, direct, []provider.ProxyProvider{testProvider{nodes: []C.Proxy{pick}}})
	if err != nil {
		t.Fatal(err)
	}
	global, err := outboundgroup.NewFallback(outboundgroup.GroupCommonOption{Name: "GLOBAL"}, outboundgroup.FallbackOption{}, direct, []provider.ProxyProvider{testProvider{nodes: []C.Proxy{adapter.NewProxy(auto)}}})
	if err != nil {
		t.Fatal(err)
	}
	proxies := map[string]C.Proxy{"GLOBAL": adapter.NewProxy(global), "pick": pick, "DIRECT": direct, "A": a}
	ps := map[string]provider.ProxyProvider{providers.ReservedName: testProvider{nodes: []C.Proxy{direct, a, pick}}}
	manager := &statistic.Manager{}
	var sample connectionSample
	check := func(mode tunnel.TunnelMode, match, want string) {
		t.Helper()
		got := sample.query(mode, []C.Rule{common.NewMatch(match)}, proxies, ps, manager)
		if want == "" && got == nil {
			return
		}
		if got == nil || got.Name != want {
			t.Fatalf("mode=%s, match=%s: expected %q, got %+v", mode, match, want, got)
		}
	}
	check(tunnel.Global, "DIRECT", "A")
	check(tunnel.Rule, "pick", "A")
	check(tunnel.Rule, "DIRECT", "A")
	sample.checked = time.Time{}
	manager.Join(testTracker{info: &statistic.TrackerInfo{Chain: C.Chain{"A", "pick"}}})
	if err := selector.Set("B"); err != nil {
		t.Fatal(err)
	}
	check(tunnel.Global, "DIRECT", "B")
	check(tunnel.Rule, "pick", "B")
	check(tunnel.Rule, "DIRECT", "B")
	manager.Join(testTracker{info: &statistic.TrackerInfo{Start: time.Unix(1, 0), Chain: C.Chain{"A"}}})
	sample.checked = time.Time{}
	check(tunnel.Rule, "DIRECT", "A")
	check(tunnel.Rule, "pick", "B")
	check(tunnel.Direct, "pick", "")
	if err := selector.Set("DIRECT"); err != nil {
		t.Fatal(err)
	}
	check(tunnel.Global, "pick", "")
}

func TestLoadBalanceOnlyUsesItsOwnConnections(t *testing.T) {
	lb := adapter.NewProxy(outbound.NewBase(outbound.BaseOption{Name: "lb", Type: C.LoadBalance}))
	proxies := map[string]C.Proxy{"GLOBAL": lb, "A": testNode{name: "A", kind: C.Trojan}, "B": testNode{name: "B", kind: C.Http}}
	manager := &statistic.Manager{}
	tracker := testTracker{info: &statistic.TrackerInfo{Start: time.Unix(1, 0), Chain: C.Chain{"A", "lb", "GLOBAL"}}}
	manager.Join(tracker)
	manager.Join(testTracker{info: &statistic.TrackerInfo{Start: time.Unix(2, 0), Chain: C.Chain{"B", "other"}}})
	var sample connectionSample
	query := func() *ActiveProxy { return sample.query(tunnel.Global, nil, proxies, nil, manager) }
	if got := query(); got == nil || got.Name != "A" {
		t.Fatalf("expected A, got %+v", got)
	}
	checked := sample.checked
	manager.Leave(tracker)
	if got := query(); got != nil || checked != sample.checked {
		t.Fatalf("closed tracker or extra scan: %+v", got)
	}
}
