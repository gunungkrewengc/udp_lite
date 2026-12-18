package com.litetunnel.app

import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.Session
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class LocalSocks5Server(
    private val sessionProvider: () -> Session?,
    private val udpgwEnabled: Boolean,
    private val udpgwPort: Int,
    private val logger: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r ->
        Thread(r, "LiteTunnel-S5").apply { isDaemon = true }
    }

    fun start(port: Int = 10808): Boolean {
        return try {
            val ss = ServerSocket(port, 64, InetAddress.getByName("127.0.0.1"))
            serverSocket = ss
            running.set(true)
            pool.execute {
                while (running.get()) {
                    try {
                        val client = ss.accept()
                        client.tcpNoDelay = true
                        pool.execute { handleClient(client) }
                    } catch (_: Throwable) {
                        if (!running.get()) break
                    }
                }
            }
            true
        } catch (t: Throwable) {
            logger("SOCKS5 gagal bind port $port: ${t.message}")
            false
        }
    }

    fun stop() {
        running.set(false)
        try { serverSocket?.close() } catch (_: Throwable) {}
        serverSocket = null
        try { pool.shutdownNow() } catch (_: Throwable) {}
    }

    private fun handleClient(client: Socket) {
        try {
            client.soTimeout = 15_000
            val ins = DataInputStream(client.getInputStream())
            val out = client.getOutputStream()

            val ver = ins.readUnsignedByte()
            if (ver != 0x05) {
                client.close()
                return
            }
            val nMethods = ins.readUnsignedByte()
            val methods = ByteArray(nMethods)
            ins.readFully(methods)
            out.write(byteArrayOf(0x05, 0x00))
            out.flush()

            ins.readUnsignedByte() // VER
            val cmd = ins.readUnsignedByte()
            ins.readUnsignedByte() // RSV
            val atyp = ins.readUnsignedByte()

            val dstHost = when (atyp) {
                0x01 -> {
                    val b = ByteArray(4)
                    ins.readFully(b)
                    InetAddress.getByAddress(b).hostAddress ?: ""
                }
                0x03 -> {
                    val len = ins.readUnsignedByte()
                    val b = ByteArray(len)
                    ins.readFully(b)
                    String(b, Charsets.UTF_8)
                }
                0x04 -> {
                    val b = ByteArray(16)
                    ins.readFully(b)
                    InetAddress.getByAddress(b).hostAddress ?: ""
                }
                else -> {
                    sendReply(out, 0x08)
                    client.close()
                    return
                }
            }
            val dstPort = ins.readUnsignedShort()
            client.soTimeout = 0

            when (cmd) {
                0x01 -> handleTcpConnect(client, ins, out, dstHost, dstPort)
                0x03 -> handleUdpAssociate(client, ins, out)
                else -> {
                    sendReply(out, 0x07)
                    client.close()
                }
            }
        } catch (_: Throwable) {
            try { client.close() } catch (_: Throwable) {}
        }
    }

    private fun handleTcpConnect(
        client: Socket,
        ins: InputStream,
        out: OutputStream,
        host: String,
        port: Int
    ) {
        val sess = sessionProvider()
        if (sess == null || !sess.isConnected) {
            sendReply(out, 0x05)
            client.close()
            return
        }
        var ch: ChannelDirectTCPIP? = null
        try {
            ch = sess.openChannel("direct-tcpip") as ChannelDirectTCPIP
            ch.setHost(host)
            ch.setPort(port)
            ch.connect(10_000)

            val chIn = ch.inputStream
            val chOut = ch.outputStream
            sendReply(out, 0x00)

            val tDown = pool.submit {
                pipeStream(chIn, out)
                try { client.shutdownOutput() } catch (_: Throwable) {}
            }
            pipeStream(ins, chOut)
            try { chOut.flush() } catch (_: Throwable) {}
            try { tDown.get() } catch (_: Throwable) {}
        } catch (_: Throwable) {
            try { sendReply(out, 0x05) } catch (_: Throwable) {}
        } finally {
            try { ch?.disconnect() } catch (_: Throwable) {}
            try { client.close() } catch (_: Throwable) {}
        }
    }

    private fun handleUdpAssociate(client: Socket, ins: InputStream, out: OutputStream) {
        if (!udpgwEnabled) {
            sendReply(out, 0x07)
            client.close()
            return
        }
        val sess = sessionProvider()
        if (sess == null || !sess.isConnected) {
            sendReply(out, 0x05)
            client.close()
            return
        }

        var udpSock: DatagramSocket? = null
        var ch: ChannelDirectTCPIP? = null
        val alive = AtomicBoolean(true)
        try {
            udpSock = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
            val localPort = udpSock.localPort

            ch = sess.openChannel("direct-tcpip") as ChannelDirectTCPIP
            ch.setHost("127.0.0.1")
            ch.setPort(udpgwPort)
            ch.connect(8_000)

            val gwIn = DataInputStream(ch.inputStream)
            val gwOut = ch.outputStream

            val rep = byteArrayOf(
                0x05, 0x00, 0x00, 0x01,
                127, 0, 0, 1,
                ((localPort ushr 8) and 0xFF).toByte(),
                (localPort and 0xFF).toByte()
            )
            out.write(rep)
            out.flush()

            val conIdGen = AtomicInteger(1)
            val keyToId = ConcurrentHashMap<String, Int>()
            val idToClient = ConcurrentHashMap<Int, InetSocketAddress>()
            val writeLock = Any()

            val sockRef = udpSock
            val gwReader = pool.submit {
                try {
                    while (alive.get() && running.get()) {
                        val b0 = gwIn.readUnsignedByte()
                        val b1 = gwIn.readUnsignedByte()
                        val pktLen = b0 or (b1 shl 8)
                        if (pktLen < 3 || pktLen > 65535) break
                        val body = ByteArray(pktLen)
                        gwIn.readFully(body)

                        val flags = body[0].toInt() and 0xFF
                        val conId = (body[1].toInt() and 0xFF) or ((body[2].toInt() and 0xFF) shl 8)
                        if ((flags and 0x01) != 0) continue

                        val isV6 = (flags and 0x08) != 0
                        val addrLen = if (isV6) 16 else 4
                        if (pktLen < 3 + addrLen + 2) continue

                        val clientAddr = idToClient[conId] ?: continue
                        val baos = ByteArrayOutputStream(pktLen + 10)
                        baos.write(0)
                        baos.write(0)
                        baos.write(0)
                        baos.write(if (isV6) 0x04 else 0x01)
                        baos.write(body, 3, addrLen + 2)
                        val payloadOff = 3 + addrLen + 2
                        val payloadLen = pktLen - payloadOff
                        if (payloadLen > 0) {
                            baos.write(body, payloadOff, payloadLen)
                        }
                        val outBytes = baos.toByteArray()
                        sockRef.send(DatagramPacket(outBytes, outBytes.size, clientAddr))
                    }
                } catch (_: Throwable) {
                } finally {
                    alive.set(false)
                    try { sockRef.close() } catch (_: Throwable) {}
                }
            }

            val udpReader = pool.submit {
                val buf = ByteArray(8192)
                try {
                    while (alive.get() && running.get()) {
                        val dp = DatagramPacket(buf, buf.size)
                        sockRef.receive(dp)
                        val len = dp.length
                        if (len < 8) continue
                        if (buf[2].toInt() != 0) continue

                        val atyp = buf[3].toInt() and 0xFF
                        val dstAddrBytes: ByteArray
                        val portOff: Int
                        val isV6: Boolean
                        when (atyp) {
                            0x01 -> {
                                if (len < 10) continue
                                dstAddrBytes = buf.copyOfRange(4, 8)
                                portOff = 8
                                isV6 = false
                            }
                            0x04 -> {
                                if (len < 22) continue
                                dstAddrBytes = buf.copyOfRange(4, 20)
                                portOff = 20
                                isV6 = true
                            }
                            0x03 -> {
                                val dLen = buf[4].toInt() and 0xFF
                                if (len < 5 + dLen + 2) continue
                                val dom = String(buf, 5, dLen, Charsets.UTF_8)
                                val resolved = try { InetAddress.getByName(dom).address } catch (_: Throwable) { continue }
                                dstAddrBytes = resolved
                                portOff = 5 + dLen
                                isV6 = (resolved.size == 16)
                            }
                            else -> continue
                        }
                        val dstPortHi = buf[portOff].toInt() and 0xFF
                        val dstPortLo = buf[portOff + 1].toInt() and 0xFF
                        val dstPort = (dstPortHi shl 8) or dstPortLo
                        val payloadOff = portOff + 2
                        val payloadLen = len - payloadOff
                        if (payloadLen < 0) continue

                        val sender = InetSocketAddress(dp.address, dp.port)
                        val key = "${dp.port}:${dstAddrBytes.contentHashCode()}:$dstPort"
                        val conId = keyToId.computeIfAbsent(key) {
                            val id = (conIdGen.getAndIncrement() and 0xFFFF).let { if (it == 0) 1 else it }
                            idToClient[id] = sender
                            id
                        }
                        idToClient[conId] = sender

                        var flags = 0
                        if (dstPort == 53) flags = flags or 0x04
                        if (isV6) flags = flags or 0x08

                        val totalBodyLen = 3 + dstAddrBytes.size + 2 + payloadLen
                        val pkt = ByteArray(2 + totalBodyLen)
                        pkt[0] = (totalBodyLen and 0xFF).toByte()
                        pkt[1] = ((totalBodyLen ushr 8) and 0xFF).toByte()
                        pkt[2] = flags.toByte()
                        pkt[3] = (conId and 0xFF).toByte()
                        pkt[4] = ((conId ushr 8) and 0xFF).toByte()
                        System.arraycopy(dstAddrBytes, 0, pkt, 5, dstAddrBytes.size)
                        val pIdx = 5 + dstAddrBytes.size
                        pkt[pIdx] = dstPortHi.toByte()
                        pkt[pIdx + 1] = dstPortLo.toByte()
                        if (payloadLen > 0) {
                            System.arraycopy(buf, payloadOff, pkt, pIdx + 2, payloadLen)
                        }
                        synchronized(writeLock) {
                            gwOut.write(pkt)
                            gwOut.flush()
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    alive.set(false)
                }
            }

            val tmp = ByteArray(64)
            while (alive.get() && running.get()) {
                val r = ins.read(tmp)
                if (r == -1) break
            }
            alive.set(false)
            gwReader.cancel(true)
            udpReader.cancel(true)
        } catch (_: Throwable) {
            try { sendReply(out, 0x05) } catch (_: Throwable) {}
        } finally {
            alive.set(false)
            try { udpSock?.close() } catch (_: Throwable) {}
            try { ch?.disconnect() } catch (_: Throwable) {}
            try { client.close() } catch (_: Throwable) {}
        }
    }

    private fun pipeStream(src: InputStream, dst: OutputStream) {
        val buf = ByteArray(16384)
        try {
            while (running.get()) {
                val n = src.read(buf)
                if (n <= 0) break
                dst.write(buf, 0, n)
                dst.flush()
            }
        } catch (_: Throwable) {}
    }

    private fun sendReply(out: OutputStream, status: Int) {
        out.write(byteArrayOf(0x05, status.toByte(), 0x00, 0x01, 0, 0, 0, 0, 0, 0))
        out.flush()
    }
}
