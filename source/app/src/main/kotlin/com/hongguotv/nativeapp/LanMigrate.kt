// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.os.Build
import com.hongguotv.core.BackupData
import com.hongguotv.core.LibraryBackup
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.OkHttpClient
import okhttp3.Request

/** 同一局域网内发现到的旧手机。 */
internal data class MigratePeer(val name: String, val host: String, val port: Int)

/**
 * 换机迁移：旧手机端。开一个只认 6 位配对码的临时 HTTP 服务，并每秒广播一次，
 * 让新手机不用扫码、不用填 IP 就能找到并拉取记录。
 */
internal class MigrateServer(
    address: String,
    private val name: String,
    private val code: String,
    private val backup: String,
    private val onPulled: () -> Unit = {},
    private val onExpired: () -> Unit = {},
    ttlMillis: Long = 300_000,
) : Closeable {
    private val stopped = AtomicBoolean()
    private val delivered = AtomicBoolean()
    private val deadline = System.nanoTime() + ttlMillis.coerceIn(30_000, 300_000) * 1_000_000
    private val local =
        InetAddress.getByName(address).also {
            require(it.isLoopbackAddress || it.isSiteLocalAddress) { "只在局域网内使用" }
        }
    private val listener = ServerSocket(0, 4, local).apply { soTimeout = 250 }
    private val port = listener.localPort
    private val beacon =
        runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
            }
        }.getOrNull()

    val summary = "$name · ${local.hostAddress}:$port"

    init {
        require(backup.toByteArray(Charsets.UTF_8).size <= LibraryBackup.MAX_BYTES) { "记录过多，无法迁移" }
        Thread({ serve() }, "hongguotv-migrate-server").apply {
            isDaemon = true
            start()
        }
        Thread({ beacon() }, "hongguotv-migrate-beacon").apply {
            isDaemon = true
            start()
        }
    }

    private fun beacon() {
        val socket = beacon ?: return
        val payload = MigrateProtocol.announce(name, port).toByteArray(Charsets.UTF_8)
        val packet =
            runCatching {
                DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), MigrateProtocol.PORT)
            }.getOrNull() ?: return
        while (!stopped.get() && System.nanoTime() < deadline) {
            runCatching { socket.send(packet) }
            runCatching { Thread.sleep(1_200) }
        }
    }

    private fun serve() {
        try {
            while (!stopped.get() && System.nanoTime() < deadline) {
                val socket =
                    try {
                        listener.accept()
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                socket.use {
                    it.soTimeout = 4_000
                    runCatching { handle(it) }
                }
            }
        } catch (_: Exception) {
            /* 关闭窗口会打断 accept。 */
        } finally {
            if (stopped.compareAndSet(false, true)) {
                close()
                onExpired()
            }
        }
    }

    private fun handle(socket: Socket) {
        if (!socket.inetAddress.let { it.isLoopbackAddress || it.isSiteLocalAddress }) return
        val input = BufferedInputStream(socket.getInputStream())
        val request = line(input).split(' ')
        if (request.size != 3) return
        var size = 0
        while (true) {
            val next = line(input)
            size += next.length + 2
            if (size > 8192 || next.isEmpty()) break
        }
        if (stopped.get() || System.nanoTime() >= deadline) return respond(socket, 410, "已过期")
        val path = request[1].substringBefore('?')
        val given =
            request[1].substringAfter("code=", "").substringBefore('&').takeIf { request[1].contains("code=") }
        if (path != "/migrate") return respond(socket, 404, "无可迁移数据")
        if (given == null || !given.equals(code, ignoreCase = true)) return respond(socket, 403, "配对码不正确")
        if (!delivered.compareAndSet(false, true)) return respond(socket, 410, "本次迁移已完成")
        respond(socket, 200, backup, "application/json; charset=utf-8")
        stopped.set(true)
        runCatching { listener.close() }
        onPulled()
    }

    private fun line(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (out.size() < 4096) {
            val next = input.read()
            if (next < 0) throw java.io.EOFException()
            if (next == 10) return out.toString("US-ASCII").trimEnd('\r')
            out.write(next)
        }
        throw java.io.IOException("Header too large")
    }

    private fun respond(socket: Socket, code: Int, message: String, type: String = "text/plain; charset=utf-8") {
        val body = message.toByteArray(Charsets.UTF_8)
        val head =
            buildString {
                append("HTTP/1.1 ").append(code).append(' ').append(if (code == 200) "OK" else "Error").append("\r\n")
                append("Content-Type: ").append(type).append("\r\n")
                append("Content-Length: ").append(body.size).append("\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }
        runCatching {
            socket.getOutputStream().apply {
                write(head.toByteArray(Charsets.US_ASCII))
                write(body)
                flush()
            }
        }
    }

    override fun close() {
        stopped.set(true)
        runCatching { listener.close() }
        runCatching { beacon?.close() }
    }
}

/** 换机迁移：新手机端。先广播发现，再按配对码拉取。 */
internal object MigrateClient {
    private val http =
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()

    private val codePattern = Regex("[0-9]{6}")

    fun isValidCode(code: String) = codePattern.matches(code)

    @Suppress("DEPRECATION")
    fun discover(timeoutMs: Long = 2_500): List<MigratePeer> {
        val found = LinkedHashMap<String, MigratePeer>()
        val socket =
            runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 250
                    bind(InetSocketAddress(MigrateProtocol.PORT))
                }
            }.getOrNull() ?: return emptyList()
        try {
            val deadline = System.nanoTime() + timeoutMs * 1_000_000
            val buffer = ByteArray(2048)
            while (System.nanoTime() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val peer = MigrateProtocol.parse(String(packet.data, 0, packet.length, Charsets.UTF_8)) ?: continue
                val host = packet.address?.hostAddress ?: continue
                found["$host:${peer.port}"] = MigratePeer(peer.name, host, peer.port)
            }
        } finally {
            runCatching { socket.close() }
        }
        return found.values.toList()
    }

    /** 返回 (数据, 错误提示)。 */
    fun pull(peer: MigratePeer, code: String): Pair<BackupData?, String> {
        val request =
            runCatching {
                Request.Builder()
                    .url("http://${peer.host}:${peer.port}/migrate?code=$code")
                    .header("Accept", "application/json")
                    .build()
            }.getOrNull() ?: return null to "地址无效"
        return runCatching {
            http.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) return@use null to body.ifBlank { "旧手机拒绝了请求（${response.code}）" }
                val data =
                    runCatching { LibraryBackup.decode(body) }.getOrNull()
                        ?: return@use null to "旧手机返回的记录格式不对，请确认两端都是 4.7.16 及以上版本"
                data to ""
            }
        }.getOrElse { null to (it.message ?: "连接失败") }
    }
}

private object MigrateProtocol {
    const val PORT = 45_882
    private const val SERVICE = "hg-migrate-1"
    private val namePattern = Regex("[A-Za-z0-9 一-龥._-]{0,32}")

    fun announce(name: String, port: Int): String =
        """{"svc":"$SERVICE","name":"${name.filter { it.isLetterOrDigit() || it.isWhitespace() || it in "._-一" }}","port":$port}"""

    fun parse(raw: String): MigratePeer? {
        val json =
            runCatching { org.json.JSONObject(raw) }.getOrNull() ?: return null
        if (json.optString("svc") != SERVICE) return null
        val port = json.optInt("port", 0)
        if (port !in 1..65_535) return null
        val name = json.optString("name").takeIf { namePattern.matches(it) }?.ifBlank { null }
            ?: (Build.MODEL?.ifBlank { null } ?: "旧手机")
        return MigratePeer(name, "", port)
    }
}
