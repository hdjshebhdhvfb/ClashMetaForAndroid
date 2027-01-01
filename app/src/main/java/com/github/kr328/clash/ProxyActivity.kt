package com.github.kr328.clash

import com.github.kr328.clash.common.log.Log
import com.github.kr328.clash.common.util.intent
import com.github.kr328.clash.core.Clash
import com.github.kr328.clash.core.model.ProxyGroup
import com.github.kr328.clash.design.ProxyDesign
import com.github.kr328.clash.design.model.ProxyState
import com.github.kr328.clash.design.ui.ToastDuration
import com.github.kr328.clash.util.withClash
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import com.github.kr328.clash.design.R as DesignR

class ProxyActivity : BaseActivity<ProxyDesign>() {
    override suspend fun main() {
        val mode = withClash { queryOverride(Clash.OverrideSlot.Session).mode }
        val names = withClash { queryProxyGroupNames(uiStore.proxyExcludeNotSelectable) }
        val states = List(names.size) { ProxyState("?") }
        val unorderedStates = names.indices.map { names[it] to states[it] }.toMap()
        val reloadLock = Semaphore(10)
        val groupLocks = List(names.size) { Mutex() }

        val design = ProxyDesign(
            this,
            mode,
            names,
            uiStore
        )

        setContentDesign(design)

        // A slow initial load or sort must not overwrite a more recent test result.
        suspend fun reload(index: Int): ProxyGroup = groupLocks[index].withLock {
            val state = states[index]
            val selected = state.now
            val group = reloadLock.withPermit {
                withClash { queryProxyGroup(names[index], uiStore.proxySort) }
            }
            if (state.now == selected) state.now = group.now
            design.updateGroup(index, group.proxies, group.type == "Selector", state, unorderedStates)
            group
        }

        design.requests.send(ProxyDesign.Request.ReloadAll)

        while (isActive) {
            select<Unit> {
                events.onReceive {
                    when (it) {
                        Event.ProfileLoaded -> {
                            val newNames = withClash {
                                queryProxyGroupNames(uiStore.proxyExcludeNotSelectable)
                            }

                            if (newNames != names) {
                                startActivity(ProxyActivity::class.intent)

                                finish()
                            }
                        }
                        else -> Unit
                    }
                }
                design.requests.onReceive {
                    when (it) {
                        ProxyDesign.Request.ReLaunch -> {
                            startActivity(ProxyActivity::class.intent)

                            finish()
                        }
                        ProxyDesign.Request.ReloadAll -> {
                            names.indices.forEach { idx ->
                                design.requests.trySend(ProxyDesign.Request.Reload(idx))
                            }
                        }
                        is ProxyDesign.Request.Reload -> {
                            launch { reload(it.index) }
                        }
                        is ProxyDesign.Request.Select -> {
                            withClash {
                                patchSelector(names[it.index], it.name)
                            }

                            states[it.index].now = it.name
                            design.requestRedrawVisible()
                        }
                        is ProxyDesign.Request.UrlTest -> {
                            val index = it.index
                            launch {
                                try {
                                    design.testDelay(names[index]) { reload(index) }
                                } finally {
                                    design.finishUrlTesting(index)
                                }
                            }
                        }
                        is ProxyDesign.Request.PatchMode -> {
                            design.showModeSwitchTips()

                            withClash {
                                val o = queryOverride(Clash.OverrideSlot.Session)

                                o.mode = it.mode

                                patchOverride(Clash.OverrideSlot.Session, o)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun ProxyDesign.testDelay(name: String, reload: suspend () -> ProxyGroup) {
        val message = try {
            withTimeoutOrNull(60_000L) {
                // Read partial results while the single manual check runs in the service.
                val refresh = launch {
                    while (isActive) {
                        delay(2_000L)
                        reload()
                    }
                }
                val completed = try {
                    withClash { healthCheck(name) }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("Delay test did not finish", e)
                    false
                } finally {
                    refresh.cancelAndJoin()
                }
                val group = reload()
                when {
                    !completed -> DesignR.string.delay_test_incomplete
                    group.proxies.none { it.delay in 1..65534 } -> DesignR.string.delay_test_no_result
                    else -> DesignR.string.delay_test_complete
                }
            } ?: DesignR.string.delay_test_incomplete
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Could not refresh delay test results", e)
            DesignR.string.delay_test_incomplete
        }
        showToast(getString(message, name), ToastDuration.Short)
    }
}
