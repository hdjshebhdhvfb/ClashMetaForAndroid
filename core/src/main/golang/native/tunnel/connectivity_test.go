package tunnel

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/adapter/provider"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
	P "github.com/metacubex/mihomo/constant/provider"
)

func TestManualGroupCheck(t *testing.T) {
	for _, tc := range []struct {
		name, primary, extra, want string
	}{
		{"empty GLOBAL URL", "", "", "/default"},
		{"provider's own URL", "/custom", "", "/custom"},
		{"group URL on empty provider", "", "/group", "/group"},
		{"unexpected status is not a success", "", "/failure", "/failure"},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var requests atomic.Int32
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				requests.Add(1)
				if r.Method != http.MethodHead || r.URL.Path != tc.want {
					t.Errorf("unexpected test request %s %s", r.Method, r.URL.Path)
				}
				if tc.want == "/failure" {
					w.WriteHeader(http.StatusBadGateway)
					return
				}
				w.WriteHeader(http.StatusNoContent)
			}))
			defer server.Close()

			nodes := []C.Proxy{adapter.NewProxy(outbound.NewDirect())}
			url := ""
			if tc.primary != "" {
				url = server.URL + tc.primary
			}
			hc := provider.NewHealthCheck(nodes, url, 1000, 0, true, nil)
			pr, err := provider.NewCompatibleProvider("test", nodes, hc)
			if err != nil {
				t.Fatal(err)
			}
			defer pr.Close()
			if tc.extra != "" {
				expected, err := utils.NewUnsignedRanges[uint16]("204")
				if err != nil {
					t.Fatal(err)
				}
				pr.RegisterHealthCheckTask(server.URL+tc.extra, expected, "", 0)
			}
			group, err := outboundgroup.NewSelector(outboundgroup.GroupCommonOption{Name: "GLOBAL"}, outboundgroup.SelectorOption{}, nodes[0], []P.ProxyProvider{pr})
			if err != nil {
				t.Fatal(err)
			}
			if err := checkGroup(context.Background(), group, server.URL+"/default"); err != nil {
				t.Fatal(err)
			}
			if requests.Load() != 1 || pr.HealthCheckURL() != url {
				t.Fatalf("got %d requests, provider URL %q", requests.Load(), pr.HealthCheckURL())
			}
			got := convertProxies(group.Proxies(), nil)[0].Delay
			if tc.want == "/failure" {
				if got != 65535 {
					t.Fatalf("failed status displayed as %d ms", got)
				}
			} else if got < 1 || got >= 65535 || uint16(got) != latestDelay(nodes[0]) {
				t.Fatalf("incorrect UI delay %d", got)
			}
		})
	}
}

type slowProvider struct {
	P.ProxyProvider
	done chan struct{}
}

func (s slowProvider) HealthCheckURL() string { return "https://example.invalid" }
func (s slowProvider) HealthCheck()           { <-s.done }

func TestManualCheckStopsWaitingForProvider(t *testing.T) {
	provider := slowProvider{done: make(chan struct{})}
	defer close(provider.done)
	group, err := outboundgroup.NewSelector(outboundgroup.GroupCommonOption{Name: "test"}, outboundgroup.SelectorOption{}, nil, []P.ProxyProvider{provider})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	if err := checkGroup(ctx, group, ""); !errors.Is(err, context.DeadlineExceeded) {
		t.Fatalf("expected deadline, got %v", err)
	}
}

func TestFallbackHonorsFilterAndPrioritizesUnmeasuredNodes(t *testing.T) {
	start := time.Now()
	old := &testNode{history: []C.DelayHistory{{Time: start.Add(-time.Minute)}}}
	fresh := &testNode{history: []C.DelayHistory{{Time: start}}}
	unmeasured := &testNode{}
	filtered := &testNode{}
	visible := map[C.Proxy]bool{old: true, fresh: true, unmeasured: true}
	got := untested([]C.Proxy{old, filtered, fresh, unmeasured, old}, visible, start)
	if len(got) != 2 || got[0] != unmeasured || got[1] != old {
		t.Fatalf("wanted the unmeasured and old nodes only, got %v", got)
	}
}
