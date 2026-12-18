package com.hazy.puppycam.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * The one connection to the server. Sends a tiny ping every 50 s (answered at the edge) and
 * reconnects by itself, immediately when the network comes back. Use from the main thread.
 */
class Link(
    private val ctx: Context, private val account: Account, private val role: String,
    private val scope: CoroutineScope, private val onMessage: (JsonObject) -> Unit, private val onClosedByServer: (Int) -> Unit = {},
) {
    companion object {
        /** Made once per process, so the server knows a reconnect is the same viewer and keeps its call alive. */
        val cid = (1..12).map { "abcdefghijklmnopqrstuvwxyz0123456789".random() }.joinToString("")
    }
    val connected = MutableStateFlow(false)
    private var ws: WebSocket? = null
    private var gen = 0
    private var fails = 0
    private var running = false
    private var retry: Job? = null
    private var pinger: Job? = null
    private var pongDue = false
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val net = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch { if (running && !connected.value) { fails = 0; open() } } }
        override fun onLost(network: Network) { scope.launch { if (running && connected.value) drop() } }
    }

    fun start() {
        if (running) return
        running = true; fails = 0
        cm.registerDefaultNetworkCallback(net)
        open()
    }
    fun stop() {
        if (!running) return
        running = false
        runCatching { cm.unregisterNetworkCallback(net) }
        gen++; retry?.cancel(); pinger?.cancel()
        ws?.close(1000, null); ws = null
        connected.value = false
    }
    fun send(m: JsonObject): Boolean = connected.value && ws?.send(m.toString()) == true
    fun send(vararg p: Pair<String, Any?>) = send(obj(*p))

    private fun open() {
        retry?.cancel(); pinger?.cancel(); ws?.cancel()
        val mine = ++gen
        val token = account.token ?: return onClosedByServer(4001)
        val req = Request.Builder().url("${account.server}/api/ws?role=$role${if (role == "viewer") "&cid=$cid" else ""}").header("Authorization", "Bearer $token").build()
        ws = account.http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = on(mine) {
                connected.value = true; fails = 0; pongDue = false
                pinger = scope.launch {
                    while (true) {
                        delay(50_000)
                        if (pongDue) { drop(); break }
                        pongDue = true; webSocket.send("ping")
                    }
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text == "pong") return on(mine) { pongDue = false }
                val m = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
                on(mine) { pongDue = false; onMessage(m) }
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); lost(code) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(if (response?.code == 401) 4001 else 0)
            // 4001 signed out, 4002 another camera took over, 4005 this session is not the camera. 4003 only means a newer socket of ours replaced this one.
            private fun lost(code: Int) = on(mine) {
                if (code == 4001 || code == 4002 || code == 4005) { stop(); onClosedByServer(code) } else drop()
            }
        })
    }
    private fun on(g: Int, f: () -> Unit) { scope.launch { if (g == gen && running) f() } }

    private fun drop() {
        gen++; pinger?.cancel(); ws?.cancel(); ws = null
        connected.value = false
        if (!running) return
        val wait = longArrayOf(1, 2, 4, 8, 15, 30, 60)[fails.coerceAtMost(6)] * 1000 + (0..700).random()
        fails++
        retry = scope.launch { delay(wait); open() }
    }
}
