package com.versarje.adblockvpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Arrays

class AdBlockVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var vpnThread: Thread? = null

    companion object {
        const val ACTION_START = "com.versarje.adblockvpn.START"
        const val ACTION_STOP = "com.versarje.adblockvpn.STOP"
        const val EXTRA_DNS = "EXTRA_DNS"
        private const val CHANNEL_ID = "adblock_vpn_channel"
        private const val NOTIFICATION_ID = 1001
        @Volatile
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
                .addDnsServer(primaryDns)
                .addRoute(primaryDns, 32)
                .allowFamily(OsConstants.AF_INET6) // 5G / Wi-Fi IPv6 kilitlenmesini önler
                .setMtu(1500)

            // Kendi uygulamamızı döngüden hariç tut
            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {}

            vpnInterface = builder.establish() ?: run {
                stopVpn()
                return
            }
            isRunning = true

            // Tüneldeki DNS paketlerini okuyup gerçek sunucuya ileten arka plan döngüsü
            vpnThread = Thread {
                val fd = vpnInterface?.fileDescriptor ?: return@Thread
                val input = FileInputStream(fd)
                val output = FileOutputStream(fd)
                val packet = ByteArray(32767)
                val dnsSocket = DatagramSocket()
                protect(dnsSocket) // Kendi soketimizi VPN tünelinden çıkar

                try {
                    val targetDnsAddress = InetAddress.getByName(primaryDns)

                    while (isRunning && !Thread.interrupted()) {
                        val length = input.read(packet)
                        if (length <= 0) continue

                        // Sadece IPv4 (4) ve UDP (17) paketlerini işle
                        val version = (packet[0].toInt() shr 4) and 0x0F
                        val protocol = packet[9].toInt() and 0xFF
                        if (version != 4 || protocol != 17) continue

                        val ipHeaderLen = (packet[0].toInt() and 0x0F) * 4
                        val udpOffset = ipHeaderLen
                        val dstPort = ((packet[udpOffset + 2].toInt() and 0xFF) shl 8) or
                                (packet[udpOffset + 3].toInt() and 0xFF)

                        // Port 53 (DNS) ise gerçek DNS sunucusuna ilet
                        if (dstPort == 53) {
                            val payloadOffset = udpOffset + 8
                            val payloadLen = length - payloadOffset
                            if (payloadLen <= 0) continue

                            val dnsQuery = Arrays.copyOfRange(packet, payloadOffset, length)
                            val sendPacket = DatagramPacket(
                                dnsQuery,
                                dnsQuery.size,
                                targetDnsAddress,
                                53
                            )
                            dnsSocket.send(sendPacket)

                            val respBuffer = ByteArray(4096)
                            val recvPacket = DatagramPacket(respBuffer, respBuffer.size)
                            dnsSocket.receive(recvPacket)

                            // Yanıt paketini oluşturup VPN arayüzüne geri yaz
                            val respLen = ipHeaderLen + 8 + recvPacket.length
                            val respPacket = ByteArray(respLen)
                            System.arraycopy(packet, 0, respPacket, 0, ipHeaderLen + 8)

                            // Kaynak ve hedef IP'leri yer değiştir
                            System.arraycopy(packet, 16, respPacket, 12, 4)
                            System.arraycopy(packet, 12, respPacket, 16, 4)
                            // Kaynak ve hedef portları yer değiştir
                            System.arraycopy(packet, udpOffset + 2, respPacket, udpOffset, 2)
                            System.arraycopy(packet, udpOffset, respPacket, udpOffset + 2, 2)

                            // Uzunlukları güncelle
                            respPacket[2] = ((respLen shr 8) and 0xFF).toByte()
                            respPacket[3] = (respLen and 0xFF).toByte()
                            val udpLen = 8 + recvPacket.length
                            respPacket[udpOffset + 4] = ((udpLen shr 8) and 0xFF).toByte()
                            respPacket[udpOffset + 5] = (udpLen and 0xFF).toByte()

                            // UDP Checksum alanını sıfırla (IPv4'te opsiyonel)
                            respPacket[udpOffset + 6] = 0
                            respPacket[udpOffset + 7] = 0

                            // IPv4 Header Checksum hesapla (Android paketleri düşürmesin diye)
                            respPacket[10] = 0
                            respPacket[11] = 0
                            var sum = 0
                            for (i in 0 until ipHeaderLen step 2) {
                                val word = ((respPacket[i].toInt() and 0xFF) shl 8) or
                                        (respPacket[i + 1].toInt() and 0xFF)
                                sum += word
                            }
                            while ((sum shr 16) > 0) {
                                sum = (sum and 0xFFFF) + (sum shr 16)
                            }
                            val checksum = sum.inv() and 0xFFFF
                            respPacket[10] = ((checksum shr 8) and 0xFF).toByte()
                            respPacket[11] = (checksum and 0xFF).toByte()

                            System.arraycopy(recvPacket.data, 0, respPacket, payloadOffset, recvPacket.length)
                            output.write(respPacket)
                        }
                    }
                } catch (_: Exception) {
                    // Bağlantı kesildiğinde veya thread durdurulduğunda sessizce çık
                } finally {
                    try {
                        dnsSocket.close()
                    } catch (_: Exception) {}
                }
            }
            vpnThread?.start()
        } catch (_: Exception) {
            stopVpn()
        }
    }

    private fun stopVpn() {
        isRunning = false

        vpnThread?.interrupt()
        vpnThread = null

        try {
            vpnInterface?.close()
        } catch (_: Exception) {}
        vpnInterface = null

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
