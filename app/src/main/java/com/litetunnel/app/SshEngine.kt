package com.litetunnel.app

import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class SshEngine(private val logger: (String) -> Unit) {
    @Volatile private var session: Session? = null
    @Volatile private var socks5: LocalSocks5Server? = null

    fun start(cfg: TunnelConfig, socksPort: Int = 10808): Boolean {
        val acc = TunnelConfig.parseAccount(cfg.account, cfg.sshPort.toString())
        if (acc == null) {
            logger("ERROR: Format akun salah! Pakai host:port@user:pass")
            return false
        }
        val port = acc.portRaw.toIntOrNull() ?: cfg.sshPort
        logger("SSH -> ${acc.host}:$port (${cfg.sshConnType.uppercase()}) | User: ${acc.user}")

        return try {
            val jsch = JSch()
            val s = jsch.getSession(acc.user, acc.host, port)
            s.setPassword(acc.pass)
            s.setConfig("StrictHostKeyChecking", "no")
            s.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            s.setConfig("compression.s2c", "none")
            s.setConfig("compression.c2s", "none")
            s.serverAliveInterval = 15_000
            s.serverAliveCountMax = 3
            s.userInfo = object : UserInfo, UIKeyboardInteractive {
                override fun getPassphrase(): String? = null
                override fun getPassword(): String = acc.pass
                override fun promptPassword(message: String?): Boolean = true
                override fun promptPassphrase(message: String?): Boolean = false
                override fun promptYesNo(message: String?): Boolean = true
                override fun showMessage(message: String?) {
                    if (!message.isNullOrBlank()) logger("SSH Msg: ${message.trim()}")
                }
                override fun promptKeyboardInteractive(
                    destination: String?,
                    name: String?,
                    instruction: String?,
                    prompt: Array<out String>?,
                    echo: BooleanArray?
                ): Array<String> = Array(prompt?.size ?: 1) { acc.pass }
            }

            s.setSocketFactory(createSocketFactory(cfg, acc.host, port))
            logger("SSH: Handshake & autentikasi...")
            s.connect(12_000)
            session = s
            logger("SSH: Terhubung! (${s.serverVersion})")

            val s5 = LocalSocks5Server(
                sessionProvider = { session },
                udpgwEnabled = cfg.udpgwEnabled,
                udpgwPort = cfg.udpgwPort,
                logger = logger
            )
            if (!s5.start(socksPort)) {
                stop()
                return false
            }
            socks5 = s5
            val gwDesc = if (cfg.udpgwEnabled) "UDPGW:${cfg.udpgwPort}" else "UDPGW:OFF"
            logger("SOCKS5 lokal siap di 127.0.0.1:$socksPort ($gwDesc)")
            true
        } catch (t: Throwable) {
            logger("SSH GAGAL: ${t.javaClass.simpleName} - ${t.message}")
            stop()
            false
        }
    }

    private fun createSocketFactory(cfg: TunnelConfig, targetHost: String, targetPort: Int): SocketFactory {
        return object : SocketFactory {
            override fun createSocket(host: String, port: Int): Socket {
                val rawSock = Socket()
                rawSock.tcpNoDelay = true
                rawSock.connect(InetSocketAddress(host, port), 10_000)

                return when (cfg.sshConnType) {
                    TunnelConfig.SSH_SSL -> {
                        val sniHost = cfg.sni.ifEmpty { targetHost }
                        logger("TLS: Handshake SNI=$sniHost")
                        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
                            override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                            override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                        })
                        val sc = SSLContext.getInstance("TLS")
                        sc.init(null, trustAll, SecureRandom())
                        val sslSock = sc.socketFactory.createSocket(rawSock, sniHost, port, true) as SSLSocket
                        val params = sslSock.sslParameters
                        try {
                            params.serverNames = listOf(SNIHostName(sniHost))
                            sslSock.sslParameters = params
                        } catch (_: Throwable) {}
                        sslSock.startHandshake()
                        if (cfg.sshPayload.isNotBlank() && cfg.sshPayload.contains("HTTP", true)) {
                            sendPayloadAndReadResponse(sslSock, cfg.sshPayload, targetHost, targetPort)
                        }
                        sslSock
                    }
                    TunnelConfig.SSH_PAYLOAD -> {
                        sendPayloadAndReadResponse(rawSock, cfg.sshPayload, targetHost, targetPort)
                        rawSock
                    }
                    else -> rawSock
                }
            }

            override fun getInputStream(socket: Socket): InputStream = socket.getInputStream()
            override fun getOutputStream(socket: Socket): OutputStream = socket.getOutputStream()
        }
    }

    private fun sendPayloadAndReadResponse(sock: Socket, template: String, host: String, port: Int) {
        val payload = template
            .replace("[host_port]", "$host:$port")
            .replace("[host]", host)
            .replace("[port]", port.toString())
            .replace("[protocol]", "HTTP/1.1")
            .replace("[crlf]", "\r\n")
            .replace("[lf]", "\n")
            .replace("[cr]", "\r")
        logger("Payload: Mengirim HTTP request...")
        sock.soTimeout = 8_000
        sock.getOutputStream().write(payload.toByteArray(Charsets.UTF_8))
        sock.getOutputStream().flush()

        val ins = sock.getInputStream()
        val headerBuf = StringBuilder()
        var state = 0
        while (true) {
            val b = ins.read()
            if (b == -1) break
            val c = b.toChar()
            headerBuf.append(c)
            state = when {
                state == 0 && c == '\r' -> 1
                state == 1 && c == '\n' -> 2
                state == 2 && c == '\r' -> 3
                state == 3 && c == '\n' -> 4
                else -> 0
            }
            if (state == 4 || headerBuf.length > 4096) break
        }
        val firstLine = headerBuf.toString().lineSequence().firstOrNull()?.trim() ?: "(kosong)"
        logger("Payload Respon: $firstLine")
        sock.soTimeout = 0
    }

    fun isConnected(): Boolean = try {
        session?.isConnected == true
    } catch (_: Throwable) {
        false
    }

    fun stop() {
        try { socks5?.stop() } catch (_: Throwable) {}
        socks5 = null
        try { session?.disconnect() } catch (_: Throwable) {}
        session = null
    }
}
