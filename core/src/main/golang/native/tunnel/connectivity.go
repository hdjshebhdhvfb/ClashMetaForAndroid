package tunnel

import (
	"context"
	"fmt"
	"sort"
	"strings"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/tunnel"
	"golang.org/x/sync/errgroup"
)

// HealthCheck is a user-initiated test, not a change to the provider's schedule.
func HealthCheck(name string) error {
	p := tunnel.Proxies()[name]
	if p == nil {
		return fmt.Errorf("proxy group %q no longer exists", name)
	}
	group, ok := p.Adapter().(outboundgroup.ProxyGroup)
	if !ok {
		return fmt.Errorf("%q is not a proxy group", name)
	}

	ctx, cancel := context.WithTimeout(context.Background(), 50*time.Second)
	defer cancel()
	return checkGroup(ctx, group, C.DefaultTestURL)
}

func checkGroup(ctx context.Context, group outboundgroup.ProxyGroup, fallbackURL string) error {
	// Keep configured URLs, filters, timeouts and expected status codes. Even
	// providers with an empty primary URL may have group-specific test URLs.
	providers := group.Providers()
	finished := make(chan provider.ProxyProvider, len(providers))
	start := time.Now()
	for _, pr := range providers {
		go func(p provider.ProxyProvider) {
			p.HealthCheck()
			finished <- p
		}(pr)
	}

	var tests errgroup.Group
	tests.SetLimit(10)
	var visible map[C.Proxy]bool
	for range providers {
		select {
		case <-ctx.Done():
			// Provider checks have their own deadlines. Don't hold the UI
			// or its JNI reference while waiting for them to finish.
			return ctx.Err()
		case pr := <-finished:
			if strings.TrimSpace(pr.HealthCheckURL()) != "" {
				continue
			}
			// GLOBAL's built-in provider has no URL. Start supplementing
			// skipped members as soon as their own provider finishes.
			if visible == nil {
				visible = make(map[C.Proxy]bool)
				for _, member := range group.Proxies() {
					visible[member] = true
				}
			}
			for _, member := range untested(pr.Proxies(), visible, start) {
				if ctx.Err() != nil {
					return ctx.Err()
				}
				p := member
				tests.Go(func() error {
					if ctx.Err() == nil {
						testCtx, cancel := context.WithTimeout(ctx, 5*time.Second)
						defer cancel()
						// URLTest records both successes and failures.
						_, _ = p.URLTest(testCtx, fallbackURL, nil)
					}
					return nil
				})
			}
		}
	}
	_ = tests.Wait()
	return ctx.Err()
}

// Test never-measured nodes first so repeated tests of a large slow group
// make progress. Respect Mihomo's one-second cache, including failed tests.
func untested(nodes []C.Proxy, visible map[C.Proxy]bool, start time.Time) []C.Proxy {
	var pending []C.Proxy
	last := make(map[C.Proxy]time.Time)
	for _, p := range nodes {
		if !visible[p] {
			continue
		}
		delete(visible, p)
		if history := p.DelayHistory(); len(history) != 0 {
			last[p] = history[len(history)-1].Time
			if !last[p].Before(start.Add(-time.Second)) {
				continue
			}
		}
		pending = append(pending, p)
	}
	sort.SliceStable(pending, func(i, j int) bool { return last[pending[i]].Before(last[pending[j]]) })
	return pending
}

func HealthCheckAll() {
	// Background checks remain opt-in via the provider configuration.
	for _, name := range QueryProxyGroupNames(false) {
		if p := tunnel.Proxies()[name]; p != nil {
			if group, ok := p.Adapter().(outboundgroup.ProxyGroup); ok {
				for _, pr := range group.Providers() {
					go pr.HealthCheck()
				}
			}
		}
	}
}
