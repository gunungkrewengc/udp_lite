package com.litetunnel.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class MainActivity : Activity(), LiteVpnService.UiListener {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var tvStatus: TextView
    private lateinit var tvStats: TextView
    private lateinit var tvMeta: TextView
    private lateinit var etAccount: EditText
    private lateinit var rbModeUdp: RadioButton
    private lateinit var rbModeSsh: RadioButton
    private lateinit var btnBattery: Button
    private lateinit var btnConnect: Button
    private lateinit var tvLog: TextView
    private lateinit var scrollLog: ScrollView

    private val ticker = object : Runnable {
        override fun run() {
            refreshUi()
            if (LiteVpnService.isRunning) {
                handler.postDelayed(this, 1000L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildLayout()
        loadQuickFields()
        requestNotifPermissionIfNeeded()
    }

    override fun onStart() {
        super.onStart()
        LiteVpnService.setUiListener(this)
        refreshUi()
        handler.removeCallbacks(ticker)
        if (LiteVpnService.isRunning) handler.postDelayed(ticker, 1000L)
    }

    override fun onStop() {
        super.onStop()
        LiteVpnService.setUiListener(null)
        handler.removeCallbacks(ticker)
    }

    override fun onStateUpdated() {
        runOnUiThread {
            refreshUi()
            handler.removeCallbacks(ticker)
            if (LiteVpnService.isRunning) handler.postDelayed(ticker, 1000L)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2001 && resultCode == RESULT_OK) {
            startForegroundService(Intent(this, LiteVpnService::class.java).setAction(LiteVpnService.ACTION_START))
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(colorHex: String, radiusDp: Int = 10, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun makeBtn(text: String, bgHex: String, textHex: String = "#FFFFFF"): Button {
        return Button(this).apply {
            this.text = text
            setTextColor(Color.parseColor(textHex))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setAllCaps(true)
            background = roundedBg(bgHex, 10)
            setPadding(dp(10), dp(9), dp(10), dp(9))
            minHeight = dp(42)
        }
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "LiteTunnel v1.0"
            setTextColor(Color.parseColor("#F8FAFC"))
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val badge = TextView(this).apply {
            text = "NO-ADS • SLIM"
            setTextColor(Color.parseColor("#34D399"))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg("#064E3B", 6)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        header.addView(title)
        header.addView(badge)
        root.addView(header)

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#1E293B", 12, "#334155")
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        tvStatus = TextView(this).apply {
            text = "Status: Terputus"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        }
        tvStats = TextView(this).apply {
            text = "Durasi: 00:00:00 • ↑ 0 B • ↓ 0 B"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 12f
            setPadding(0, dp(4), 0, 0)
        }
        tvMeta = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            setPadding(0, dp(3), 0, 0)
        }
        card.addView(tvStatus)
        card.addView(tvStats)
        card.addView(tvMeta)
        root.addView(card)

        val cfgCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#111827", 10, "#1F2937")
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val rgMode = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        rbModeUdp = RadioButton(this).apply {
            id = View.generateViewId()
            text = "UDP (Hysteria+Tweak)"
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        rbModeSsh = RadioButton(this).apply {
            id = View.generateViewId()
            text = "SSH + UDPGW"
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 12.5f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        rgMode.addView(rbModeUdp)
        rgMode.addView(rbModeSsh)
        rgMode.setOnCheckedChangeListener { _, checkedId ->
            val cur = TunnelConfig.load(this)
            val newMode = if (checkedId == rbModeSsh.id) TunnelConfig.MODE_SSH else TunnelConfig.MODE_UDP
            if (cur.mode != newMode) {
                TunnelConfig.save(this, cur.copy(mode = newMode, account = etAccount.text.toString().trim()))
                refreshUi()
            }
        }
        cfgCard.addView(rgMode)

        etAccount = EditText(this).apply {
            hint = "host:port@user:pass"
            setTextColor(Color.parseColor("#F8FAFC"))
            setHintTextColor(Color.parseColor("#64748B"))
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            background = roundedBg("#0B1120", 8, "#334155")
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        cfgCard.addView(etAccount)
        root.addView(cfgCard)

        btnBattery = makeBtn("NONAKTIFKAN PEMBATASAN BATERAI", "#F59E0B", "#0F172A").apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
            setOnClickListener { openBatteryOptimization() }
        }
        root.addView(btnBattery)

        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        btnConnect = makeBtn("CONNECT", "#10B981", "#052E16").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onClickConnect() }
        }
        val btnSettings = makeBtn("PENGATURAN", "#2563EB").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showSettingsDialog() }
        }
        row1.addView(btnConnect)
        row1.addView(btnSettings)
        root.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val btnCopy = makeBtn("SALIN LOG", "#1E293B", "#CBD5E1").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("LiteTunnel Log", LiteVpnService.getLogsSnapshot()))
                Toast.makeText(this@MainActivity, "Log disalin", Toast.LENGTH_SHORT).show()
            }
        }
        val btnClear = makeBtn("HAPUS LOG", "#1E293B", "#F87171").apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { LiteVpnService.clearLogs() }
        }
        row2.addView(btnCopy)
        row2.addView(btnClear)
        root.addView(row2)

        val logLabel = TextView(this).apply {
            text = "LOG REAL-TIME"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 11.5f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10); bottomMargin = dp(5) }
        }
        root.addView(logLabel)

        scrollLog = ScrollView(this).apply {
            background = roundedBg("#0D1117", 10, "#1E293B")
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        tvLog = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setLineSpacing(dp(2).toFloat(), 1f)
        }
        scrollLog.addView(tvLog)
        root.addView(scrollLog)

        setContentView(root)
    }

    private fun loadQuickFields() {
        val cfg = TunnelConfig.load(this)
        etAccount.setText(cfg.account)
        if (cfg.mode == TunnelConfig.MODE_SSH) rbModeSsh.isChecked = true else rbModeUdp.isChecked = true
    }

    private fun refreshUi() {
        val cfg = TunnelConfig.load(this)
        val running = LiteVpnService.isRunning

        tvStatus.text = "Status: ${LiteVpnService.currentStatus}"
        tvStatus.setTextColor(
            when {
                !running -> Color.parseColor("#94A3B8")
                LiteVpnService.isConnected -> Color.parseColor("#34D399")
                LiteVpnService.currentStatus.contains("Gagal", true) -> Color.parseColor("#F87171")
                else -> Color.parseColor("#FBBF24")
            }
        )

        val uptime = if (running && LiteVpnService.startTimeElapsed > 0L) {
            formatDuration((SystemClock.elapsedRealtime() - LiteVpnService.startTimeElapsed) / 1000L)
        } else "00:00:00"
        tvStats.text = "Durasi: $uptime • ↑ ${formatBytes(LiteVpnService.txBytes)} • ↓ ${formatBytes(LiteVpnService.rxBytes)}"

        val dnsStr = if (cfg.dnsEnabled) "DNS:${cfg.dnsPrimary}" else "DNS:Auto"
        val modeDetail = if (cfg.mode == TunnelConfig.MODE_SSH) {
            "SSH(${cfg.sshConnType.uppercase()}:${cfg.sshPort}) • UDPGW:${if (cfg.udpgwEnabled) cfg.udpgwPort else "OFF"}"
        } else {
            "UDP(Up:${cfg.udpUpMbps}M/Dn:${cfg.udpDownMbps}M)"
        }
        val keepStr = "KeepVPN:${if (cfg.keepVpnService) "ON" else "OFF"} • WL:${if (cfg.wakeLockEnabled) "ON" else "OFF"}"
        tvMeta.text = "$modeDetail • $dnsStr • $keepStr"

        btnConnect.text = if (running) "DISCONNECT" else "CONNECT"
        btnConnect.background = roundedBg(if (running) "#EF4444" else "#10B981", 10)
        btnConnect.setTextColor(Color.parseColor(if (running) "#FFFFFF" else "#052E16"))

        etAccount.isEnabled = !running
        rbModeUdp.isEnabled = !running
        rbModeSsh.isEnabled = !running

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        btnBattery.visibility = if (pm.isIgnoringBatteryOptimizations(packageName)) View.GONE else View.VISIBLE

        val logs = LiteVpnService.getLogsSnapshot()
        if (tvLog.text.toString() != logs) {
            tvLog.text = logs
            scrollLog.post { scrollLog.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun onClickConnect() {
        if (LiteVpnService.isRunning) {
            startService(Intent(this, LiteVpnService::class.java).setAction(LiteVpnService.ACTION_STOP))
            return
        }
        val cur = TunnelConfig.load(this)
        val newMode = if (rbModeSsh.isChecked) TunnelConfig.MODE_SSH else TunnelConfig.MODE_UDP
        val accText = etAccount.text.toString().trim()
        TunnelConfig.save(this, cur.copy(mode = newMode, account = accText))

        val prep = VpnService.prepare(this)
        if (prep != null) {
            startActivityForResult(prep, 2001)
        } else {
            startForegroundService(Intent(this, LiteVpnService::class.java).setAction(LiteVpnService.ACTION_START))
        }
    }

    private fun showSettingsDialog() {
        val cfg = TunnelConfig.load(this)
        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor("#111827")) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(10))
        }

        fun addHeader(t: String) {
            box.addView(TextView(this).apply {
                text = t
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 12.5f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(12), 0, dp(4))
            })
        }

        fun makeEdit(label: String, value: String, hint: String, inputType: Int): EditText {
            box.addView(TextView(this).apply {
                text = label
                setTextColor(Color.parseColor("#CBD5E1"))
                textSize = 12f
                setPadding(0, dp(6), 0, dp(2))
            })
            val et = EditText(this).apply {
                setText(value)
                this.hint = hint
                this.inputType = inputType
                setTextColor(Color.parseColor("#F8FAFC"))
                setHintTextColor(Color.parseColor("#64748B"))
                textSize = 13.5f
                setSingleLine(true)
            }
            box.addView(et)
            return et
        }

        fun makeCheck(label: String, checked: Boolean): CheckBox = CheckBox(this).apply {
            text = label
            isChecked = checked
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 13f
            setPadding(0, dp(4), 0, dp(4))
            box.addView(this)
        }

        val numInt = InputType.TYPE_CLASS_NUMBER
        val txt = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI

        addHeader("STABILITAS & LAYANAN")
        val cbKeepVpn = makeCheck("KeepVpnService (Auto-Reconnect saat putus)", cfg.keepVpnService)
        val cbWakeLock = makeCheck("WakeLock (Anti-Sleep saat layar mati)", cfg.wakeLockEnabled)

        addHeader("DNS CUSTOM")
        val cbDns = makeCheck("Aktifkan DNS Custom", cfg.dnsEnabled)
        val etDns1 = makeEdit("DNS Utama", cfg.dnsPrimary, "1.1.1.1", txt)
        val etDns2 = makeEdit("DNS Cadangan (opsional)", cfg.dnsSecondary, "8.8.8.8", txt)

        addHeader("UDP TWEAK (HYSTERIA ENGINE)")
        val etUp = makeEdit("Up Bandwidth (Mbps)", cfg.udpUpMbps.toString(), "10", numInt)
        val etDown = makeEdit("Down Bandwidth (Mbps)", cfg.udpDownMbps.toString(), "50", numInt)
        val etWinConn = makeEdit("Stream Buffer (recv_window_conn)", cfg.udpRecvWinConn.toString(), "15728640", numInt)
        val etWin = makeEdit("Receive Buffer (recv_window)", cfg.udpRecvWin.toString(), "67108864", numInt)
        val etObfs = makeEdit("Obfs Password (opsional, kosong = nonaktif)", cfg.udpObfs, "", txt)
        val etHop = makeEdit("Port Hopping Interval (detik)", cfg.udpHopInterval.toString(), "10", numInt)

        addHeader("SSH & UDPGW")
        val rgSsh = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val rbDirect = RadioButton(this).apply { id = View.generateViewId(); text = "SSH Direct (TCP Langsung)"; setTextColor(Color.parseColor("#F1F5F9")) }
        val rbPayload = RadioButton(this).apply { id = View.generateViewId(); text = "SSH + HTTP Payload / WebSocket"; setTextColor(Color.parseColor("#F1F5F9")) }
        val rbSsl = RadioButton(this).apply { id = View.generateViewId(); text = "SSH + SSL/TLS (SNI)"; setTextColor(Color.parseColor("#F1F5F9")) }
        rgSsh.addView(rbDirect); rgSsh.addView(rbPayload); rgSsh.addView(rbSsl)
        rgSsh.check(when (cfg.sshConnType) { TunnelConfig.SSH_PAYLOAD -> rbPayload.id; TunnelConfig.SSH_SSL -> rbSsl.id; else -> rbDirect.id })
        box.addView(rgSsh)

        val etSshPort = makeEdit("Port SSH Default (dipakai jika akun pakai rentang 1-6900)", cfg.sshPort.toString(), "22 / 80 / 443", numInt)
        val cbUdpgw = makeCheck("Aktifkan UDPGW (untuk DNS/UDP di mode SSH)", cfg.udpgwEnabled)
        val etUdpgwPort = makeEdit("Port UDPGW", cfg.udpgwPort.toString(), "7300", numInt)
        val etSni = makeEdit("SNI / Bug Host (SSL/UDP, opsional)", cfg.sni, "contoh: bug.host.com", txt)
        val etPayload = makeEdit("Payload HTTP/WS", cfg.sshPayload, "GET / HTTP/1.1[crlf]Host: [host][crlf]...", txt)

        scroll.addView(box)
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Pengaturan LiteTunnel v1.0")
            .setView(scroll)
            .setNegativeButton("BATAL", null)
            .setPositiveButton("SIMPAN") { _, _ ->
                val newCfg = cfg.copy(
                    account = etAccount.text.toString().trim(),
                    mode = if (rbModeSsh.isChecked) TunnelConfig.MODE_SSH else TunnelConfig.MODE_UDP,
                    keepVpnService = cbKeepVpn.isChecked,
                    wakeLockEnabled = cbWakeLock.isChecked,
                    dnsEnabled = cbDns.isChecked,
                    dnsPrimary = etDns1.text.toString().trim().ifEmpty { "1.1.1.1" },
                    dnsSecondary = etDns2.text.toString().trim(),
                    udpUpMbps = etUp.text.toString().toIntOrNull() ?: cfg.udpUpMbps,
                    udpDownMbps = etDown.text.toString().toIntOrNull() ?: cfg.udpDownMbps,
                    udpRecvWinConn = etWinConn.text.toString().toIntOrNull() ?: cfg.udpRecvWinConn,
                    udpRecvWin = etWin.text.toString().toIntOrNull() ?: cfg.udpRecvWin,
                    udpObfs = etObfs.text.toString().trim(),
                    udpHopInterval = etHop.text.toString().toIntOrNull() ?: cfg.udpHopInterval,
                    sshConnType = when (rgSsh.checkedRadioButtonId) {
                        rbPayload.id -> TunnelConfig.SSH_PAYLOAD
                        rbSsl.id -> TunnelConfig.SSH_SSL
                        else -> TunnelConfig.SSH_DIRECT
                    },
                    sshPort = etSshPort.text.toString().toIntOrNull() ?: cfg.sshPort,
                    udpgwEnabled = cbUdpgw.isChecked,
                    udpgwPort = etUdpgwPort.text.toString().toIntOrNull() ?: cfg.udpgwPort,
                    sni = etSni.text.toString().trim(),
                    sshPayload = etPayload.text.toString()
                )
                TunnelConfig.save(this, newCfg)
                Toast.makeText(this, "Pengaturan disimpan", Toast.LENGTH_SHORT).show()
                refreshUi()
            }
            .show()
    }

    private fun openBatteryOptimization() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Throwable) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Throwable) {}
        }
    }

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1002)
            }
        }
    }

    private fun formatDuration(totalSec: Long): String {
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
    }

    private fun formatBytes(b: Long): String {
        return when {
            b >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
            b >= 1_048_576L -> String.format(Locale.US, "%.2f MB", b / 1_048_576.0)
            b >= 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            else -> "$b B"
        }
    }
}
