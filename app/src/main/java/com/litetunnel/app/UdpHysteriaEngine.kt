package com.litetunnel.app

import android.content.Context
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

class UdpHysteriaEngine(
    private val context: Context,
    private val logger: (String) -> Unit
) {
    @Volatile private var process: Process? = null

    fun start(cfg: TunnelConfig, socksPort: Int = 10808): Boolean {
        val acc = TunnelConfig.parseAccount(cfg.account, "1-6900")
        if (acc == null) {
            logger("ERROR: Format akun salah! Pakai host:1-6900@user:pass")
            return false
        }

        val binFile = File(context.applicationInfo.nativeLibraryDir, "libhysteria.so")
        if (!binFile.exists()) {
            logger("ERROR: Mesin libhysteria.so tidak ditemukan di APK!")
            return false
        }

        logger("UDP: Resolve host ${acc.host}...")
        val resolvedHost = try {
            val all = InetAddress.getAllByName(acc.host)
            val best = all.firstOrNull { it is Inet4Address } ?: all.firstOrNull()
            val ip = best?.hostAddress ?: acc.host
            if (ip.contains(":") && !ip.startsWith("[")) "[$ip]" else ip
        } catch (t: Throwable) {
            logger("WARN: DNS resolve gagal (${t.message}), pakai host langsung")
            acc.host
        }
        val serverAddr = "$resolvedHost:${acc.portRaw}"
        val sniName = cfg.sni.ifEmpty { acc.host }
        val authStr = if (acc.pass.isNotEmpty()) "${acc.user}:${acc.pass}" else acc.user

        val json = JSONObject().apply {
            put("server", serverAddr)
            put("protocol", "udp")
            put("up_mbps", cfg.udpUpMbps)
            put("down_mbps", cfg.udpDownMbps)
            put("auth_str", authStr)
            put("server_name", sniName)
            put("insecure", true)
            put("recv_window_conn", cfg.udpRecvWinConn)
            put("recv_window", cfg.udpRecvWin)
            put("hop_interval", cfg.udpHopInterval)
            if (cfg.udpObfs.isNotBlank()) {
                put("obfs", cfg.udpObfs)
            }
            put("socks5", JSONObject().apply {
                put("listen", "127.0.0.1:$socksPort")
            })
        }

        val cfgFile = File(context.filesDir, "udp_client.json")
        cfgFile.writeText(json.toString(2))

        logger("UDP -> $serverAddr | Up:${cfg.udpUpMbps}M Down:${cfg.udpDownMbps}M | Buf:${cfg.udpRecvWinConn}/${cfg.udpRecvWin}")

        return try {
            val proc = ProcessBuilder(binFile.absolutePath, "client", "-c", cfgFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            process = proc

            Thread({
                try {
                    BufferedReader(InputStreamReader(proc.inputStream)).use { br ->
                        var line: String?
                        while (br.readLine().also { line = it } != null) {
                            val clean = line!!.trim()
                            if (clean.isNotEmpty()) logger("UDP: $clean")
                        }
                    }
                } catch (_: Throwable) {}
            }, "LiteTunnel-UdpLog").apply {
                isDaemon = true
                start()
            }

            val deadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < deadline) {
                if (!proc.isAlive) {
                    logger("UDP GAGAL (exit=${proc.exitValue()}): Server kemungkinan memakai protokol UDP Custom tertutup ePro (bukan Hysteria standar).")
                    stop()
                    return false
                }
                if (isPortOpen("127.0.0.1", socksPort)) {
                    logger("UDP Terhubung! SOCKS5 siap di 127.0.0.1:$socksPort")
                    return true
                }
                Thread.sleep(250L)
            }
            logger("UDP TIMEOUT: Handshake >8s tanpa respon SOCKS5")
            stop()
            false
        } catch (t: Throwable) {
            logger("UDP ERROR: ${t.message}")
            stop()
            false
        }
    }

    private fun isPortOpen(host: String, port: Int): Boolean {
        return try {
            Socket().use { s ->
                s.connect(InetSocketAddress(host, port), 200)
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun isAlive(): Boolean = try {
        process?.isAlive == true
    } catch (_: Throwable) {
        false
    }

    fun stop() {
        try { process?.destroy() } catch (_: Throwable) {}
        try { process?.destroyForcibly() } catch (_: Throwable) {}
        process = null
    }
}
