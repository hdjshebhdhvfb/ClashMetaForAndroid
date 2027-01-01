package com.github.kr328.clash.service.clash.module

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.VpnService
import androidx.annotation.RequiresApi
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.service.R

@RequiresApi(31)
internal fun vpnStopAction(service: Service): Notification.Action? {
    if (service !is VpnService) return null

    // Use the same protected receiver and graceful shutdown as the main screen.
    val intent = Intent(Intents.ACTION_VPN_REQUEST_STOP)
        .setPackage(service.packageName)
        .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
    val stop = PendingIntent.getBroadcast(
        service, R.id.nf_vpn_status, intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT
    )
    // Promoted notifications often render actions as text only.
    val label = "⏹\uFE0E  ${service.getText(R.string.fluid_cloud_stop_vpn)}"
    return Notification.Action.Builder(null, label, stop)
        .setAuthenticationRequired(true)
        .build()
}
