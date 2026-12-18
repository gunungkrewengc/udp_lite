package com.litetunnel.app

import android.content.Context

data class ParsedAccount(
    val host: String,
    val portRaw: String,
    val user: String,
    val pass: String
)

data class TunnelConfig(
    val mode: String = MODE_UDP,
    val account: String = "id3vvip.ipservers.my.id:1-6900@bajigur7777:bajigur7777",
    val sshConnType: String = SSH_DIRECT,
    val sshPort: Int = 22,
    val sshPayload: String = "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]",
    val sni: String = "",
    val udpgwEnabled: Boolean = true,
    val udpgwPort: Int = 7300,
    val udpUpMbps: Int = 10,
    val udpDownMbps: Int = 50,
    val udpRecvWinConn: Int = 15728640,
    val udpRecvWin: Int = 67108864,
    val udpObfs: String = "",
    val udpHopInterval: Int = 10,
    val dnsEnabled: Boolean = true,
    val dnsPrimary: String = "1.1.1.1",
    val dnsSecondary: String = "8.8.8.8",
    val keepVpnService: Boolean = true,
    val wakeLockEnabled: Boolean = true
) {
    companion object {
        const val PREFS = "litetunnel_v1_prefs"
        const val MODE_UDP = "udp"
        const val MODE_SSH = "ssh"

        const val SSH_DIRECT = "direct"
        const val SSH_PAYLOAD = "payload"
        const val SSH_SSL = "ssl"

        fun parseAccount(raw: String, fallbackPort: String): ParsedAccount? {
            val s = raw.trim()
            if (s.isEmpty()) return null
            val atIdx = s.lastIndexOf('@')
            if (atIdx <= 0 || atIdx >= s.length - 1) return null
            val serverPart = s.substring(0, atIdx).trim()
            val authPart = s.substring(atIdx + 1).trim()

            val colonAuth = authPart.indexOf(':')
            val user = if (colonAuth >= 0) authPart.substring(0, colonAuth) else authPart
            val pass = if (colonAuth >= 0) authPart.substring(colonAuth + 1) else ""

            val colonSrv = serverPart.lastIndexOf(':')
            val host: String
            val portRaw: String
            if (colonSrv > 0) {
                host = serverPart.substring(0, colonSrv).trim()
                portRaw = serverPart.substring(colonSrv + 1).trim().ifEmpty { fallbackPort }
            } else {
                host = serverPart
                portRaw = fallbackPort
            }
            if (host.isEmpty() || user.isEmpty()) return null
            return ParsedAccount(host, portRaw, user, pass)
        }

        fun load(context: Context): TunnelConfig {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return TunnelConfig(
                mode = p.getString("mode", MODE_UDP) ?: MODE_UDP,
                account = p.getString("account", "id3vvip.ipservers.my.id:1-6900@bajigur7777:bajigur7777")
                    ?: "id3vvip.ipservers.my.id:1-6900@bajigur7777:bajigur7777",
                sshConnType = p.getString("ssh_conn_type", SSH_DIRECT) ?: SSH_DIRECT,
                sshPort = p.getInt("ssh_port", 22).coerceIn(1, 65535),
                sshPayload = p.getString(
                    "ssh_payload",
                    "GET / HTTP/1.1[crlf]Host: [host][crlf]Upgrade: websocket[crlf]Connection: Upgrade[crlf][crlf]"
                ) ?: "",
                sni = (p.getString("sni", "") ?: "").trim(),
                udpgwEnabled = p.getBoolean("udpgw_enabled", true),
                udpgwPort = p.getInt("udpgw_port", 7300).coerceIn(1, 65535),
                udpUpMbps = p.getInt("udp_up_mbps", 10).coerceIn(1, 1000),
                udpDownMbps = p.getInt("udp_down_mbps", 50).coerceIn(1, 1000),
                udpRecvWinConn = p.getInt("udp_recv_win_conn", 15728640).coerceIn(65536, 134217728),
                udpRecvWin = p.getInt("udp_recv_win", 67108864).coerceIn(131072, 268435456),
                udpObfs = (p.getString("udp_obfs", "") ?: "").trim(),
                udpHopInterval = p.getInt("udp_hop_interval", 10).coerceIn(5, 300),
                dnsEnabled = p.getBoolean("dns_enabled", true),
                dnsPrimary = (p.getString("dns_primary", "1.1.1.1") ?: "1.1.1.1").trim().ifEmpty { "1.1.1.1" },
                dnsSecondary = (p.getString("dns_secondary", "8.8.8.8") ?: "8.8.8.8").trim(),
                keepVpnService = p.getBoolean("keep_vpn_service", true),
                wakeLockEnabled = p.getBoolean("wake_lock_enabled", true)
            )
        }

        fun save(context: Context, cfg: TunnelConfig) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("mode", cfg.mode)
                .putString("account", cfg.account.trim())
                .putString("ssh_conn_type", cfg.sshConnType)
                .putInt("ssh_port", cfg.sshPort.coerceIn(1, 65535))
                .putString("ssh_payload", cfg.sshPayload)
                .putString("sni", cfg.sni.trim())
                .putBoolean("udpgw_enabled", cfg.udpgwEnabled)
                .putInt("udpgw_port", cfg.udpgwPort.coerceIn(1, 65535))
                .putInt("udp_up_mbps", cfg.udpUpMbps.coerceIn(1, 1000))
                .putInt("udp_down_mbps", cfg.udpDownMbps.coerceIn(1, 1000))
                .putInt("udp_recv_win_conn", cfg.udpRecvWinConn.coerceIn(65536, 134217728))
                .putInt("udp_recv_win", cfg.udpRecvWin.coerceIn(131072, 268435456))
                .putString("udp_obfs", cfg.udpObfs.trim())
                .putInt("udp_hop_interval", cfg.udpHopInterval.coerceIn(5, 300))
                .putBoolean("dns_enabled", cfg.dnsEnabled)
                .putString("dns_primary", cfg.dnsPrimary.trim().ifEmpty { "1.1.1.1" })
                .putString("dns_secondary", cfg.dnsSecondary.trim())
                .putBoolean("keep_vpn_service", cfg.keepVpnService)
                .putBoolean("wake_lock_enabled", cfg.wakeLockEnabled)
                .apply()
        }
    }
}
