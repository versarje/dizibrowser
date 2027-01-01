package com.versarje.adblockvpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat

class AdBlockVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null

    companion object {
        const val ACTION_START = "com.versarje.adblockvpn.START"
        const val ACTION_STOP = "com.versarje.adblockvpn.STOP"
        const val EXTRA_DNS = "EXTRA_DNS"
        private const val CHANNEL_ID = "adblock_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        var isRunning = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val dnsServer = intent.getStringExtra(EXTRA_DNS) ?: "94.140.14.14"
                startVpn(dnsServer)
            }
        }
        return START_STICKY
    }

    private fun startVpn(primaryDns: String) {
        if (vpnInterface != null) {
            stopVpn()
        }

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(primaryDns))

        try {
            val builder = Builder()
                .setSession("AdBlock VPN")
                .addAddress("10.0.0.2", 32)
                // Sadece DNS sunucularını tünelden geçirir (hız kaybı olmaz)
                .addDnsServer(primaryDns)
                .addDnsServer("94.140.15.15")
                .addRoute(primaryDns, 32)
                .addRoute("94.140.15.15", 32)
                .setMtu(1500)

            // Kendi uygulamamızı döngüden hariç tut
            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {}

            vpnInterface = builder.establish()
            isRunning = true
        } catch (e: Exception) {
            stopVpn()
        }
    }

    private fun stopVpn() {
        try {
            vpnInterface?.close()
        } catch (_: Exception) {}
        vpnInterface = null
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "AdBlock VPN Durumu",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(dns: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Reklam Engelleyici Aktif")
            .setContentText("DNS: $dns • Arka planda korunuyor")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }
}
