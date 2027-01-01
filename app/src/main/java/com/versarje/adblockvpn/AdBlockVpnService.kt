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
import java.io.BufferedReader
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URL
import java.util.Arrays
import java.util.concurrent.ConcurrentHashMap

class AdBlockVpnService : VpnService() {

    private var vpnInterface: ParcelFileDescriptor? = null
    private var vpnThread: Thread? = null

    // GitHub'dan indirilen engelli alan adları (Hızlı arama için Set)
    private val blockedDomains = ConcurrentHashMap.newKeySet<String>()

    // Kullanılacak GitHub / Hosts listeleri
    private val blocklistUrls = listOf(
        "https://adaway.org/hosts.txt",
        "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/hosts/light.txt",
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    )

    companion object {
        const val ACTION_START = "com.versarje.adblockvpn.START"
        const val ACTION_STOP = "com.versarje.adblockvpn.STOP"
        const val EXTRA_DNS = "EXTRA_DNS"
        private const val CHANNEL_ID = "adblock_vpn_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning = false
        @Volatile
        var startTime: Long = 0L
        @Volatile
        var blockedCount: Int = 0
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

        // Arka planda GitHub engelleme listelerini indir
        Thread { loadBlocklists() }.start()

        try {
            val builder = Builder()
                .setSession("Kalkan DNS")
                .addAddress("10.0.0.2", 32)
                .addDnsServer(primaryDns)
                .addRoute(primaryDns, 32)
                .allowFamily(OsConstants.AF_INET6)
                .setMtu(1500)

            try {
                builder.addDisallowedApplication(packageName)
            } catch (_: Exception) {}

            vpnInterface = builder.establish() ?: run {
                stopVpn()
                return
            }
            isRunning = true
            startTime = System.currentTimeMillis()
            blockedCount = 0

            vpnThread = Thread {
                val fd = vpnInterface?.fileDescriptor ?: return@Thread
                val input = FileInputStream(fd)
                val output = FileOutputStream(fd)
                val packet = ByteArray(32767)
                val dnsSocket = DatagramSocket()
                protect(dnsSocket)

                try {
                    val targetDnsAddress = InetAddress.getByName(primaryDns)

                    while (isRunning && !Thread.interrupted()) {
                        val length = input.read(packet)
                        if (length <= 0) continue

                        val version = (packet[0].toInt() shr 4) and 0x0F
                        val protocol = packet[9].toInt() and 0xFF
                        if (version != 4 || protocol != 17) continue

                        val ipHeaderLen = (packet[0].toInt() and 0x0F) * 4
                        val udpOffset = ipHeaderLen
                        val dstPort = ((packet[udpOffset + 2].toInt() and 0xFF) shl 8) or
                                (packet[udpOffset + 3].toInt() and 0xFF)

                        if (dstPort == 53) {
                            val payloadOffset = udpOffset + 8
                            val payloadLen = length - payloadOffset
                            if (payloadLen <= 12) continue

                            val dnsQuery = Arrays.copyOfRange(packet, payloadOffset, length)
                            val queriedDomain = extractDomainName(dnsQuery)

                            val dnsResponseBytes: ByteArray = if (queriedDomain != null && isBlocked(queriedDomain)) {
                                blockedCount++
                                buildBlockedDnsResponse(dnsQuery)
                            } else {
                                val sendPacket = DatagramPacket(dnsQuery, dnsQuery.size, targetDnsAddress, 53)
                                dnsSocket.send(sendPacket)

                                val respBuffer = ByteArray(4096)
                                val recvPacket = DatagramPacket(respBuffer, respBuffer.size)
                                dnsSocket.receive(recvPacket)
                                Arrays.copyOf(recvPacket.data, recvPacket.length)
                            }

                            writeDnsResponsePacket(output, packet, ipHeaderLen, udpOffset, payloadOffset, dnsResponseBytes)
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try { dnsSocket.close() } catch (_: Exception) {}
                }
            }
            vpnThread?.start()
        } catch (_: Exception) {
            stopVpn()
        }
    }

    // GitHub'dan hosts dosyalarını okuyup alan adlarını belleğe alır
    private fun loadBlocklists() {
        val tempSet = HashSet<String>()
        for (urlStr in blocklistUrls) {
            try {
                val conn = URL(urlStr).openConnection()
                conn.connectTimeout = 5000
                conn.readTimeout = 8000
                BufferedReader(InputStreamReader(conn.getInputStream())).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val trimmed = line?.trim() ?: continue
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
                        val parts = trimmed.split(Regex("\\s+"))
                        if (parts.size >= 2 && (parts[0] == "0.0.0.0" || parts[0] == "127.0.0.1")) {
                            val domain = parts[1].lowercase()
                            if (domain != "localhost" && domain != "0.0.0.0") {
                                tempSet.add(domain)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        blockedDomains.clear()
        blockedDomains.addAll(tempSet)
    }

    // Alt alan adı dahil kara listede mi kontrol eder
    private fun isBlocked(domain: String): Boolean {
        val lower = domain.lowercase()
        if (blockedDomains.contains(lower)) return true
        var index = lower.indexOf('.')
        while (index != -1 && index < lower.length - 1) {
            val parent = lower.substring(index + 1)
            if (blockedDomains.contains(parent)) return true
            index = lower.indexOf('.', index + 1)
        }
        return false
    }

    // DNS sorgu paketinden alan adını çıkarır
    private fun extractDomainName(dnsQuery: ByteArray): String? {
        try {
            val sb = StringBuilder()
            var pos = 12
            while (pos < dnsQuery.size) {
                val len = dnsQuery[pos].toInt() and 0xFF
                if (len == 0) break
                if (pos + len >= dnsQuery.size) return null
                if (sb.isNotEmpty()) sb.append('.')
                for (i in 1..len) {
                    sb.append(dnsQuery[pos + i].toInt().toChar())
                }
                pos += len + 1
            }
            return if (sb.isNotEmpty()) sb.toString() else null
        } catch (_: Exception) {
            return null
        }
    }

    // Engellenen domain için boş (0.0.0.0 / NXDOMAIN) DNS yanıtı üretir
    private fun buildBlockedDnsResponse(query: ByteArray): ByteArray {
        val resp = query.copyOf()
        if (resp.size >= 12) {
            resp[2] = (resp[2].toInt() or 0x80).toByte() // QR = 1 (Response)
            resp[3] = 0x83.toByte() // RA = 1, RCODE = 3 (NXDOMAIN - Bulunamadı)
        }
        return resp
    }

    private fun writeDnsResponsePacket(
        output: FileOutputStream,
        origPacket: ByteArray,
        ipHeaderLen: Int,
        udpOffset: Int,
        payloadOffset: Int,
        dnsPayload: ByteArray
    ) {
        val respLen = ipHeaderLen + 8 + dnsPayload.size
        val respPacket = ByteArray(respLen)
        System.arraycopy(origPacket, 0, respPacket, 0, ipHeaderLen + 8)

        System.arraycopy(origPacket, 16, respPacket, 12, 4)
        System.arraycopy(origPacket, 12, respPacket, 16, 4)
        System.arraycopy(origPacket, udpOffset + 2, respPacket, udpOffset, 2)
        System.arraycopy(origPacket, udpOffset, respPacket, udpOffset + 2, 2)

        respPacket[2] = ((respLen shr 8) and 0xFF).toByte()
        respPacket[3] = (respLen and 0xFF).toByte()
        val udpLen = 8 + dnsPayload.size
        respPacket[udpOffset + 4] = ((udpLen shr 8) and 0xFF).toByte()
        respPacket[udpOffset + 5] = (udpLen and 0xFF).toByte()

        respPacket[udpOffset + 6] = 0
        respPacket[udpOffset + 7] = 0

        respPacket[10] = 0
        respPacket[11] = 0
        var sum = 0
        for (i in 0 until ipHeaderLen step 2) {
            val word = ((respPacket[i].toInt() and 0xFF) shl 8) or (respPacket[i + 1].toInt() and 0xFF)
            sum += word
        }
        while ((sum shr 16) > 0) {
            sum = (sum and 0xFFFF) + (sum shr 16)
        }
        val checksum = sum.inv() and 0xFFFF
        respPacket[10] = ((checksum shr 8) and 0xFF).toByte()
        respPacket[11] = (checksum and 0xFF).toByte()

        System.arraycopy(dnsPayload, 0, respPacket, payloadOffset, dnsPayload.size)
        output.write(respPacket)
    }

    private fun stopVpn() {
        isRunning = false
        startTime = 0L
        vpnThread?.interrupt()
        vpnThread = null
        try { vpnInterface?.close() } catch (_: Exception) {}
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
                "Kalkan DNS Durumu",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(dns: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Kalkan DNS Aktif")
            .setContentText("GitHub listeleri yüklü • DNS: $dns")
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .build()
    }
}
