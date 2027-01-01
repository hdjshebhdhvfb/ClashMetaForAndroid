package tunnel

import (
	"testing"
	"time"

	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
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
}

func (p testNode) Name() string                   { return p.name }
func (p testNode) Type() C.AdapterType            { return p.kind }
func (p testNode) DelayHistory() []C.DelayHistory { return p.history }

type testProvider struct {
	provider.ProxyProvider
	nodes []C.Proxy
}

func (p testProvider) Proxies() []C.Proxy { return p.nodes }

func TestActiveProxySelectsNewestOpenNode(t *testing.T) {
	manager := &statistic.Manager{}
	proxies := map[string]C.Proxy{
		"local": testNode{kind: C.Direct},
		"A":     testNode{kind: C.Http},
		"B":     testNode{kind: C.Vmess, history: []C.DelayHistory{{Delay: 89}, {Delay: 42}}},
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
