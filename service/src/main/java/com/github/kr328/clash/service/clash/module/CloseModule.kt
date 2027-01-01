package com.github.kr328.clash.service.clash.module

import android.app.Service
import android.net.VpnService
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.common.log.Log

class CloseModule(service: Service) : Module<CloseModule.RequestClose>(service) {
    object RequestClose

    override suspend fun run() {
        val broadcasts = receiveBroadcast {
            addAction(Intents.ACTION_CLASH_REQUEST_STOP)
            // A delayed VPN button tap must never stop a proxy-only service.
            if (service is VpnService) addAction(Intents.ACTION_VPN_REQUEST_STOP)
        }

        broadcasts.receive()

        Log.d("User request close")

        return enqueueEvent(RequestClose)
    }
}
