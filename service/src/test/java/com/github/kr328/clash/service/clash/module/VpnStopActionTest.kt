package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.content.Intent
import android.net.VpnService
import android.os.Looper
import com.github.kr328.clash.common.Global
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.constants.Permissions
import com.github.kr328.clash.service.util.sendBroadcastSelf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36, 37])
class VpnStopActionTest {
    class ProxyService : Service() {
        override fun onBind(intent: Intent?) = null
    }

    @Test
    fun stopButtonOnlySignalsTheRunningVpn() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        Global.init(app)
        shadowOf(app).grantPermissions(Permissions.RECEIVE_SELF_BROADCASTS)
        val vpn = Robolectric.setupService(VpnService::class.java)
        val proxy = Robolectric.setupService(ProxyService::class.java)
        assertNull(vpnStopAction(proxy))
        val button = requireNotNull(vpnStopAction(vpn))
        assertTrue(button.title.startsWith("⏹"))
        assertTrue(button.isAuthenticationRequired)
        assertTrue(button.actionIntent.isImmutable)
        assertTrue(button.actionIntent.isBroadcast)
        assertEquals(app.packageName, shadowOf(button.actionIntent).savedIntent.`package`)

        val vpnReceiver = launch(start = CoroutineStart.UNDISPATCHED) { CloseModule(vpn).execute() }
        val proxyReceiver = launch(start = CoroutineStart.UNDISPATCHED) { CloseModule(proxy).execute() }
        button.actionIntent.send()
        shadowOf(Looper.getMainLooper()).idle()
        yield()
        assertTrue(vpnReceiver.isCompleted)
        assertTrue(proxyReceiver.isActive)

        // The existing stop command from the app must still reach proxy-only sessions.
        app.sendBroadcastSelf(Intent(Intents.ACTION_CLASH_REQUEST_STOP))
        shadowOf(Looper.getMainLooper()).idle()
        yield()
        assertTrue(proxyReceiver.isCompleted)
    }
}
