package com.versarje.adblockvpn

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var toggleBtn: Button
    private lateinit var dnsSpinner: Spinner

    private val dnsOptions = listOf(
        "AdGuard DNS (Reklam & Bahis)" to "94.140.14.14",
        "AdGuard Aile (Agresif)" to "94.140.14.15",
        "ControlD (Reklam & Takipçi)" to "76.76.2.2"
    )

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            startVpnService()
        } else {
            Toast.makeText(this, "VPN izni verilmedi", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Android 13+ bildirim izni
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#0F172A"))
            setPadding(64, 64, 64, 64)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val title = TextView(this).apply {
            text = "AdBlock VPN"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        statusText = TextView(this).apply {
            text = "KORUMA KAPALI"
            textSize = 15f
            setTextColor(Color.parseColor("#94A3B8"))
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 64)
        }

        val spinnerLabel = TextView(this).apply {
            text = "DNS Filtre Sunucusu:"
            textSize = 14f
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 0, 0, 12)
        }

        dnsSpinner = Spinner(this).apply {
            val names = dnsOptions.map { it.first }
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                names
            )
            setBackgroundColor(Color.parseColor("#1E293B"))
            setPadding(24, 16, 24, 16)
        }

        toggleBtn = Button(this).apply {
            text = "BAĞLAN"
            textSize = 18f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(420, 160).apply {
                topMargin = 72
            }
        }

        root.addView(title)
        root.addView(statusText)
        root.addView(spinnerLabel)
        root.addView(dnsSpinner)
        root.addView(toggleBtn)
        setContentView(root)

        toggleBtn.setOnClickListener {
            if (AdBlockVpnService.isRunning) {
                stopVpnService()
            } else {
                val prepareIntent = VpnService.prepare(this)
                if (prepareIntent != null) {
                    vpnPermissionLauncher.launch(prepareIntent)
                } else {
                    startVpnService()
                }
            }
        }

        updateUI()
    }

    override fun onResume() {
        super.onResume()
        updateUI()
    }

    private fun startVpnService() {
        val selectedDns = dnsOptions[dnsSpinner.selectedItemPosition].second
        val intent = Intent(this, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_START
            putExtra(AdBlockVpnService.EXTRA_DNS, selectedDns)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        AdBlockVpnService.isRunning = true
        updateUI()
    }

    private fun stopVpnService() {
        val intent = Intent(this, AdBlockVpnService::class.java).apply {
            action = AdBlockVpnService.ACTION_STOP
        }
        startService(intent)
        AdBlockVpnService.isRunning = false
        updateUI()
    }

    private fun updateUI() {
        val bg = GradientDrawable().apply {
            cornerRadius = 80f
            setColor(
                if (AdBlockVpnService.isRunning) Color.parseColor("#EF4444")
                else Color.parseColor("#10B981")
            )
        }
        toggleBtn.background = bg

        if (AdBlockVpnService.isRunning) {
            statusText.text = "● ARKA PLANDA KORUNUYOR"
            statusText.setTextColor(Color.parseColor("#10B981"))
            toggleBtn.text = "BAĞLANTIYI KES"
            dnsSpinner.isEnabled = false
        } else {
            statusText.text = "○ KORUMA KAPALI"
            statusText.setTextColor(Color.parseColor("#94A3B8"))
            toggleBtn.text = "BAĞLAN"
            dnsSpinner.isEnabled = true
        }
    }
}
