package com.litetunnel.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import hev.htproxy.TProxyService
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

class LiteVpnService : VpnService() {

    interface UiListener {
        fun onStateUpdated()
    }

    companion object {
        const val ACTION_START = "com.litetunnel.app.START"
        const val ACTION_STOP = "com.litetunnel.app.STOP"

        private const val CHANNEL_ID = "litetunnel_v1_channel"
        private const val NOTIF_ID = 5101
        private const val SOCKS_PORT = 10808
        private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")

        @Volatile var isRunning: Boolean = false
        @Volatile var isConnected: Boolean = false
        @Volatile var currentStatus: String = "Terputus"
        @Volatile var startTimeElapsed: Long = 0L
        @Volatile var txBytes: Long = 0L
        @Volatile var rxBytes: Long = 0L

        private val logLock = Any()
        private val logBuffer = ArrayDeque<String>(120)
        @Volatile private var uiListener: UiListener? = null

        fun setUiListener(l: UiListener?) {
            uiListener = l
        }

        fun getLogsSnapshot(): String = synchronized(logLock) {
            if (logBuffer.isEmpty()) "Siap uji koneksi. Pilih mode UDP atau SSH lalu tekan CONNECT."
            else logBuffer.joinToString("\n")
        }

        fun clearLogs() {
            synchronized(logLock) { logBuffer.clear() }
            uiListener?.onStateUpdated()
        }

        fun appendLogExternal(msg: String) {
            val line = "[${LocalTime.now().format(TIME_FMT)}] $msg"
            synchronized(logLock) {
                logBuffer.addLast(line)
                while (logBuffer.size > 120) logBuffer.removeFirst()
            }
            uiListener?.onStateUpdated()
        }
    }

    private val runningFlag = AtomicBoolean(false)
    private var wakeLock: PowerManager.WakeLock? = null
    private var tunInterface: ParcelFileDescriptor? = null
    private var sshEngine: SshEngine? = null
    private var udpEngine: UdpHysteriaEngine? = null
    private var workerThread: Thread? = null
    private var tproxyStarted = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpnAndFinish()
                return START_NOT_STICKY
            }
            else -> {
                if (!isRunning) {
                    startVpnSession()
                }
                return START_STICKY
            }
        }
    }

    override fun onRevoke() {
        addLog("VPN dicabut oleh sistem")
        stopVpnAndFinish()
        super.onRevoke()
    }

    private fun startVpnSession() {
        val cfg = TunnelConfig.load(this)
        isRunning = true
        isConnected = false
        txBytes = 0L
        rxBytes = 0L
        startTimeElapsed = SystemClock.elapsedRealtime()
        runningFlag.set(true)

        if (cfg.wakeLockEnabled) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LiteTunnel::VpnWakeLock").apply {
                setReferenceCounted(false)
                try { acquire() } catch (_: Throwable) {}
            }
        }

        val notif = buildNotification("Menghubungkan (${cfg.mode.uppercase()})...")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        addLog("=== LiteTunnel v1.0 Dimulai ===")
        addLog("Mode: ${cfg.mode.uppercase()} | KeepVPN: ${if (cfg.keepVpnService) "ON" else "OFF"} | WakeLock: ${if (cfg.wakeLockEnabled) "ON" else "OFF"}")
        setStatus("Menghubungkan...")

        workerThread = Thread({ runVpnLoop() }, "LiteTunnel-Worker").apply {
            isDaemon = true
            start()
        }
    }

    private fun runVpnLoop() {
        while (runningFlag.get()) {
            val cfg = TunnelConfig.load(this)
            val engineOk = if (cfg.mode == TunnelConfig.MODE_SSH) {
                val eng = SshEngine { addLog(it) }
                sshEngine = eng
                eng.start(cfg, SOCKS_PORT)
            } else {
                val eng = UdpHysteriaEngine(this) { addLog(it) }
                udpEngine = eng
                eng.start(cfg, SOCKS_PORT)
            }

            if (!runningFlag.get()) break

            if (!engineOk) {
                teardownTunnelOnly()
                if (!cfg.keepVpnService) {
                    setStatus("Gagal terhubung")
                    break
                }
                setStatus("Gagal - Coba lagi 3s...")
                addLog("KeepVPN: Mengulang koneksi dalam 3 detik...")
                sleepInterruptible(3_000L)
                continue
            }

            if (!setupTunAndTProxy(cfg)) {
                teardownTunnelOnly()
                if (!cfg.keepVpnService) break
                sleepInterruptible(3_000L)
                continue
            }

            isConnected = true
            val label = if (cfg.mode == TunnelConfig.MODE_SSH) "TERHUBUNG (SSH)" else "TERHUBUNG (UDP)"
            setStatus(label)
            addLog("VPN TUN AKTIF! Semua trafik diarahkan ke tunnel.")

            while (runningFlag.get()) {
                val alive = if (cfg.mode == TunnelConfig.MODE_SSH) {
                    sshEngine?.isConnected() == true
                } else {
                    udpEngine?.isAlive() == true
                }
                if (!alive) {
                    addLog("WARN: Koneksi engine terputus!")
                    break
                }
                try {
                    val st = TProxyService.TProxyGetStats()
                    if (st != null && st.size >= 4) {
                        txBytes = st[1]
                        rxBytes = st[3]
                        uiListener?.onStateUpdated()
                    }
                } catch (_: Throwable) {}
                sleepInterruptible(1_000L)
            }

            isConnected = false
            teardownTunnelOnly()

            if (!runningFlag.get()) break
            if (!cfg.keepVpnService) {
                setStatus("Terputus")
                break
            }
            setStatus("Menyambung ulang...")
            addLog("KeepVPN: Menyambung ulang dalam 2 detik...")
            sleepInterruptible(2_000L)
        }

        if (runningFlag.get()) {
            stopVpnAndFinish()
        }
    }

    private fun setupTunAndTProxy(cfg: TunnelConfig): Boolean {
        return try {
            val builder = Builder()
                .setSession("LiteTunnel")
                .setMtu(8500)
                .addAddress("10.10.0.2", 30)
                .addRoute("0.0.0.0", 0)

            if (cfg.dnsEnabled) {
                builder.addDnsServer(cfg.dnsPrimary)
                if (cfg.dnsSecondary.isNotBlank()) {
                    try { builder.addDnsServer(cfg.dnsSecondary) } catch (_: Throwable) {}
                }
                addLog("DNS Custom aktif: ${cfg.dnsPrimary}${if (cfg.dnsSecondary.isNotBlank()) " / ${cfg.dnsSecondary}" else ""}")
            } else {
                builder.addDnsServer("1.1.1.1")
            }

            try {
                builder.addDisallowedApplication(packageName)
            } catch (t: Throwable) {
                addLog("WARN addDisallowedApplication: ${t.message}")
            }

            val pfd = builder.establish()
            if (pfd == null) {
                addLog("ERROR: Izin VPN belum disetujui sistem")
                return false
            }
            tunInterface = pfd

            val tproxyCfg = File(filesDir, "tproxy.yml")
            tproxyCfg.writeText(
                "tunnel:\n" +
                    "  mtu: 8500\n" +
                    "socks5:\n" +
                    "  port: $SOCKS_PORT\n" +
                    "  address: '127.0.0.1'\n" +
                    "  udp: 'udp'\n"
            )

            TProxyService.TProxyStartService(tproxyCfg.absolutePath, pfd.fd)
            tproxyStarted = true
            true
        } catch (t: Throwable) {
            addLog("ERROR TUN/TProxy: ${t.javaClass.simpleName} - ${t.message}")
            false
        }
    }

    private fun teardownTunnelOnly() {
        if (tproxyStarted) {
            try { TProxyService.TProxyStopService() } catch (_: Throwable) {}
            tproxyStarted = false
        }
        try { tunInterface?.close() } catch (_: Throwable) {}
        tunInterface = null
        try { sshEngine?.stop() } catch (_: Throwable) {}
        sshEngine = null
        try { udpEngine?.stop() } catch (_: Throwable) {}
        udpEngine = null
    }

    private fun stopVpnAndFinish() {
        runningFlag.set(false)
        isRunning = false
        isConnected = false
        currentStatus = "Terputus"
        try { workerThread?.interrupt() } catch (_: Throwable) {}
        teardownTunnelOnly()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {}
        wakeLock = null
        addLog("=== LiteTunnel Dihentikan ===")
        uiListener?.onStateUpdated()
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        stopSelf()
    }

    override fun onDestroy() {
        runningFlag.set(false)
        isRunning = false
        isConnected = false
        teardownTunnelOnly()
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun sleepInterruptible(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    private fun addLog(msg: String) {
        appendLogExternal(msg)
    }

    private fun setStatus(st: String) {
        currentStatus = st
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(st))
        uiListener?.onStateUpdated()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(CHANNEL_ID, "LiteTunnel VPN", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(statusText: String): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        val stopPi = PendingIntent.getService(this, 2, Intent(this, LiteVpnService::class.java).setAction(ACTION_STOP), flags)
        val noIcon: Icon? = null
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle("LiteTunnel v1.0")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(noIcon, "Putuskan", stopPi).build())
            .build()
    }
}
