// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import android.content.Context
import android.os.Build
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.TimeUnit

internal data class TvPeer(val name: String, val url: String)

/** 电视端同局域网广播：手机无需扫码也能发现正在前台运行的唐三果。 */
internal class DeviceBeacon(private val name: String, private val url: String) : Closeable {
    private val closed = AtomicBoolean()
    private val socket =
        runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                soTimeout = 2500
                bind(InetSocketAddress(DeviceLink.PORT))
            }
        }.getOrNull()
    private val thread =
        socket?.let {
            Thread({
                val buffer = ByteArray(512)
                while (!closed.get()) {
                    try {
                        val packet = DatagramPacket(buffer, buffer.size)
                        it.receive(packet)
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        if (text != DeviceLink.DISCOVER) continue
                        val reply = JSONObject().put("app", "hongguotv").put("name", name).put("url", url)
                            .toString().toByteArray(Charsets.UTF_8)
                        it.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                    } catch (_: Exception) {
                        if (closed.get()) break
                    }
                }
            }, "hongguotv-device-beacon").apply { isDaemon = true; start() }
        }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { socket?.close() }
        thread?.interrupt()
    }
}

internal object DeviceLink {
    const val PORT = 46520
    const val DISCOVER = "HONGGUOTV_DISCOVER_V1"
    private val json = "application/json; charset=utf-8".toMediaType()
    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private fun broadcasts(context: Context): List<InetAddress> {
        val result = mutableListOf<InetAddress>()
        runCatching { result += InetAddress.getByName("255.255.255.255") }
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        manager?.let { cm ->
            LanInputAddresses.find(cm).forEach { row ->
                val parts = row.address.split('.')
                if (parts.size == 4) {
                    runCatching { result += InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255") }
                }
            }
        }
        return result.distinct()
    }

    fun discover(context: Context, timeoutMs: Long = 2500, found: (List<TvPeer>) -> Unit) {
        Thread({
            val peers = mutableListOf<TvPeer>()
            val socket = runCatching { DatagramSocket().apply { broadcast = true; soTimeout = 450 } }.getOrNull()
            if (socket != null) {
                try {
                    val payload = DISCOVER.toByteArray(Charsets.UTF_8)
                    val targets = broadcasts(context)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    var round = 0
                    while (System.currentTimeMillis() < deadline) {
                        if (round % 3 == 0) targets.forEach { target ->
                            runCatching { socket.send(DatagramPacket(payload, payload.size, target, PORT)) }
                        }
                        round++
                        try {
                            val buffer = ByteArray(512)
                            val packet = DatagramPacket(buffer, buffer.size)
                            socket.receive(packet)
                            val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                            val json = runCatching { JSONObject(text) }.getOrNull() ?: continue
                            if (json.optString("app") != "hongguotv") continue
                            val url = json.optString("url")
                            if (!url.startsWith("http://")) continue
                            val name = json.optString("name").ifBlank { "电视" }
                            if (peers.none { it.url == url }) peers += TvPeer(name, url)
                        } catch (_: java.net.SocketTimeoutException) {
                            // Keep broadcasting until deadline.
                        }
                    }
                } finally {
                    runCatching { socket.close() }
                }
            }
            found(peers.toList())
        }, "hongguotv-device-find").apply { isDaemon = true; start() }
    }

    fun post(url: String, body: JSONObject): JSONObject? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val origin = "${parsed.scheme}://${parsed.host}:${parsed.port}"
        val target = url.trimEnd('/') + "/api"
        val request =
            Request.Builder()
                .url(target)
                .header("Origin", origin)
                .header("X-Control-Request", "1")
                .post(body.toString().toRequestBody(json))
                .build()
        return try {
            http.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (text.isBlank()) null else JSONObject(text)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun deviceName(): String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "电视"
}
