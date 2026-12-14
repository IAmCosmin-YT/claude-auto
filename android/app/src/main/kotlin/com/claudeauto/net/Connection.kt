package com.claudeauto.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import com.claudeauto.core.SecureStore
import com.claudeauto.core.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

enum class ConnState { NOT_PAIRED, CONNECTING, CONNECTED, OFFLINE }

data class ConnStatus(
    val state: ConnState,
    val host: String = "",
    val detail: String = "",
    val attempts: Int = 0,
    val latencyMs: Long = -1,
    /** True when connected through the mobile-data tunnel instead of the local network. */
    val relay: Boolean = false,
)

/**
 * Single authenticated WebSocket to the PC companion, shared by the car screen and the phone UI.
 * Tries every host the PC announced (LAN first, then Tailscale), then the PC's mobile-data tunnel.
 * Reconnects with backoff and immediately when the network changes.
 *
 * LAN hosts use TLS pinned to the PC's certificate. The tunnel uses normal certificate checks for
 * Cloudflare and, before the token is sent, a signature proof from the PC's pinned key.
 */
class Connection(
    private val context: Context,
    private val settings: Settings,
    private val secure: SecureStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(ConnStatus(if (secure.token == null) ConnState.NOT_PAIRED else ConnState.OFFLINE))
    val status: StateFlow<ConnStatus> = _status.asStateFlow()

    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 256)
    val events: SharedFlow<JSONObject> = _events.asSharedFlow()

    @Volatile private var socket: WebSocket? = null
    @Volatile private var activeHost: String = ""
    private var loop: Job? = null
    private var users = 0
    private var wake = MutableStateFlow(0)
    private var pingSentAt = 0L

    private var clientCache: Pair<String, OkHttpClient>? = null
    private fun pinned(): OkHttpClient {
        val fp = settings.value.fingerprint
        clientCache?.let { if (it.first == fp) return it.second }
        val c = PinnedTls.client(fp).first
        clientCache = fp to c
        return c
    }

    /** Standard certificate checks (Cloudflare's public certificate) for the tunnel. */
    private val systemClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
            .pingInterval(15, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    private fun isTunnel(host: String) = host.startsWith("https://")

    fun http(host: String = activeHost): OkHttpClient = if (isTunnel(host)) systemClient else pinned()

    fun baseUrl(host: String = activeHost.ifEmpty { settings.value.hosts.firstOrNull() ?: "" }): String =
        if (isTunnel(host)) host.trimEnd('/') else "https://${hostLiteral(host)}:${settings.value.port}"

    private fun hostLiteral(h: String) = if (h.contains(':') && !h.startsWith("[")) "[$h]" else h

    /** Reference-counted: the car session and the phone UI each acquire while visible. */
    @Synchronized fun acquire() {
        users++
        if (loop?.isActive != true) loop = scope.launch { runLoop() }
    }

    @Synchronized fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) {
            loop?.cancel(); loop = null
            socket?.close(1000, "idle"); socket = null
            if (_status.value.state != ConnState.NOT_PAIRED) _status.value = ConnStatus(ConnState.OFFLINE, detail = "Paused")
        }
    }

    fun reconnectNow() { wake.value++ ; socket?.cancel() }

    init {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.registerNetworkCallback(
            NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(),
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) { if (_status.value.state != ConnState.CONNECTED) wake.value++ }
                override fun onLost(network: Network) { socket?.cancel() }
            },
        )
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (true) {
            val token = secure.token
            val s = settings.value
            if (token == null || s.hosts.isEmpty() || s.fingerprint.isEmpty()) {
                _status.value = ConnStatus(ConnState.NOT_PAIRED)
                waitForWake(5_000)
                continue
            }
            // Local addresses first (pinned TLS), then the mobile-data tunnel. The last working one leads.
            val endpoints = s.hosts + listOfNotNull(s.relayUrl.takeIf { s.useMobileData && it.isNotEmpty() })
            val order = (listOf(activeHost).filter { it in endpoints } + endpoints).distinct()
            var connected = false
            for (host in order) {
                val tunnel = isTunnel(host)
                _status.value = ConnStatus(ConnState.CONNECTING, host = if (tunnel) "mobile data" else host, attempts = attempt, relay = tunnel)
                if (tunnel && !verifyProof(host, s.fingerprint)) continue
                val closed = openSocket(host, token)
                if (closed.wasOpen) { connected = true; attempt = 0 }
                if (closed.code == 4001 || closed.unauthorized) {
                    // Token revoked on the PC: require pairing again.
                    secure.token = null
                    _status.value = ConnStatus(ConnState.NOT_PAIRED, detail = "This phone was removed on the PC. Pair again.")
                    break
                }
                if (connected) break
            }
            if (_status.value.state == ConnState.NOT_PAIRED) continue
            // Nothing answered: the PC may have restarted and got a new tunnel address.
            if (!connected && refreshRelay()) continue
            attempt++
            val backoff = if (connected) 500L else min(15_000L, 1_000L * (1 shl min(attempt, 4)))
            _status.value = ConnStatus(ConnState.OFFLINE, host = activeHost, detail = "Retrying in ${backoff / 1000}s", attempts = attempt)
            waitForWake(backoff)
        }
    }

    // ---- mobile data ---------------------------------------------------------------------------

    /**
     * Asks the tunnel endpoint to sign a fresh nonce and checks the signature against the
     * certificate pinned at pairing. A stale or reassigned tunnel address fails here, before the
     * token is ever sent.
     */
    private suspend fun verifyProof(base: String, fingerprint: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val nonce = RelayCrypto.newNonce()
            systemClient.newCall(Request.Builder().url("${base.trimEnd('/')}/api/proof?n=$nonce").build()).execute().use { r ->
                r.isSuccessful && RelayCrypto.verifyProof(JSONObject(r.body?.string().orEmpty()), nonce, fingerprint)
            }
        } catch (e: Exception) {
            Log.d(TAG, "tunnel proof failed: ${e.message}")
            false
        }
    }

    /**
     * Reads the PC's encrypted rendezvous message and updates the tunnel address.
     * Returns true when a new address was found.
     */
    suspend fun refreshRelay(): Boolean = withContext(Dispatchers.IO) {
        val s = settings.value
        val key = secure.relayKey ?: return@withContext false
        if (!s.useMobileData || s.relayTopic.isEmpty()) return@withContext false
        try {
            val base = s.relayBase.ifEmpty { "https://ntfy.sh" }.trimEnd('/')
            systemClient.newCall(Request.Builder().url("$base/${s.relayTopic}/json?poll=1&since=24h").build()).execute().use { r ->
                if (!r.isSuccessful) return@withContext false
                var newest: Pair<Long, String>? = null
                r.body?.string().orEmpty().lineSequence().filter { it.isNotBlank() }.forEach { line ->
                    val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                    if (o.optString("event") != "message") return@forEach
                    val payload = RelayCrypto.open(o.optString("message"), key) ?: return@forEach
                    val url = payload.optString("u")
                    val t = payload.optLong("t")
                    if (TUNNEL_RE.matches(url) && (newest == null || t > newest!!.first)) newest = t to url
                }
                val url = newest?.second ?: return@withContext false
                if (url == s.relayUrl) return@withContext false
                settings.update { it.copy(relayUrl = url) }
                Log.i(TAG, "PC has a new mobile-data address")
                true
            }
        } catch (e: Exception) {
            Log.d(TAG, "rendezvous lookup failed: ${e.message}")
            false
        }
    }

    /** Stores what the PC sends about its tunnel (address, and on the local network the rendezvous key). */
    private fun applyRelay(r: JSONObject?) {
        r ?: return
        val url = r.optString("url")
        val key = r.optString("key")
        if (key.isNotEmpty()) secure.relayKey = key
        val cur = settings.value
        val next = cur.copy(
            relayUrl = if (TUNNEL_RE.matches(url)) url else cur.relayUrl,
            relayTopic = r.optString("topic").ifEmpty { cur.relayTopic },
            relayBase = r.optString("base").ifEmpty { cur.relayBase },
        )
        if (next != cur) settings.update { next }
    }

    private suspend fun waitForWake(ms: Long) {
        val start = wake.value
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until && wake.value == start) delay(200)
    }

    private data class CloseInfo(val wasOpen: Boolean, val code: Int = 0, val unauthorized: Boolean = false)

    private suspend fun openSocket(host: String, token: String): CloseInfo = suspendCancellableCoroutine { cont ->
        var opened = false
        val req = Request.Builder()
            .url("${baseUrl(host).replace("https://", "wss://")}/ws?client=app")
            .header("Authorization", "Bearer $token")
            .build()
        val ws = http(host).newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened = true
                socket = webSocket
                activeHost = host
                _status.value = ConnStatus(ConnState.CONNECTED, host = if (isTunnel(host)) "mobile data" else host, relay = isTunnel(host))
                ping()
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = try { JSONObject(text) } catch (e: Exception) { return }
                if (o.optString("type") == "pong") {
                    _status.value = _status.value.copy(latencyMs = System.currentTimeMillis() - pingSentAt)
                    return
                }
                when (o.optString("type")) {
                    "hello", "relay" -> applyRelay(o.optJSONObject("relay"))
                }
                _events.tryEmit(o)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) socket = null
                if (cont.isActive) cont.resume(CloseInfo(opened, code))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket === webSocket) socket = null
                Log.d(TAG, "socket to $host failed: ${t.message}")
                if (!opened) _status.value = ConnStatus(ConnState.CONNECTING, host = if (isTunnel(host)) "mobile data" else host, detail = t.message ?: "", relay = isTunnel(host))
                if (cont.isActive) cont.resume(CloseInfo(opened, unauthorized = response?.code == 401))
            }
        })
        cont.invokeOnCancellation { ws.cancel() }
    }

    fun ping() {
        pingSentAt = System.currentTimeMillis()
        send(JSONObject().put("type", "ping").put("t", pingSentAt))
    }

    fun send(o: JSONObject): Boolean = socket?.send(o.toString()) ?: false

    val isConnected: Boolean get() = _status.value.state == ConnState.CONNECTED

    // ---- REST ----------------------------------------------------------------------------------

    suspend fun get(path: String): JSONObject = call(Request.Builder().url(baseUrl() + path).authed().build())

    suspend fun post(path: String, body: JSONObject): JSONObject =
        call(Request.Builder().url(baseUrl() + path).authed().post(body.toString().toRequestBody(JSON)).build())

    private fun Request.Builder.authed(): Request.Builder = apply { secure.token?.let { header("Authorization", "Bearer $it") } }

    private suspend fun call(req: Request): JSONObject = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { cont ->
            val call = http().newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { cont.resumeWithException(e) }
                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val text = it.body?.string().orEmpty()
                        val o = try { JSONObject(text) } catch (e: Exception) { JSONObject().put("error", text) }
                        if (it.isSuccessful) cont.resume(o) else cont.resumeWithException(IOException(o.optString("error", "HTTP ${it.code}")))
                    }
                }
            })
        }
    }

    /** Downloads an authenticated media URL (relative to the PC) into [file]. */
    suspend fun download(path: String, file: java.io.File) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(baseUrl() + path).authed().build()
        http().newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val tmp = java.io.File(file.path + ".part")
            r.body!!.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.renameTo(file)
        }
    }

    // ---- Pairing ---------------------------------------------------------------------------------

    data class PairResult(val ok: Boolean, val message: String, val fingerprint: String = "")

    /**
     * Pairs with the PC. With a QR code the fingerprint is known in advance and enforced; with a
     * typed code the certificate is captured and shown so the user can compare it with the PC.
     */
    suspend fun pair(hosts: List<String>, port: Int, code: String?, secret: String?, expectedFingerprint: String, deviceName: String): PairResult =
        withContext(Dispatchers.IO) {
            var lastError = "No address worked"
            for (host in hosts) {
                val (client, tm) = PinnedTls.client(expectedFingerprint, 10)
                val body = JSONObject().put("deviceName", deviceName)
                if (!code.isNullOrBlank()) body.put("code", code.filter { it.isDigit() })
                if (!secret.isNullOrBlank()) body.put("secret", secret)
                val req = Request.Builder().url("https://${hostLiteral(host)}:$port/api/pair").post(body.toString().toRequestBody(JSON)).build()
                try {
                    client.newCall(req).execute().use { r ->
                        val o = JSONObject(r.body?.string().orEmpty().ifEmpty { "{}" })
                        if (!r.isSuccessful) return@withContext PairResult(false, o.optString("error", "HTTP ${r.code}"))
                        val fp = o.optString("fingerprint")
                        if (fp != tm.seenFingerprint) return@withContext PairResult(false, "Certificate mismatch during pairing")
                        secure.token = o.getString("token")
                        val announced = o.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                        settings.update {
                            it.copy(hosts = (listOf(host) + announced + hosts).distinct(), port = o.optInt("port", port), fingerprint = fp, serverName = o.optString("serverName"))
                        }
                        applyRelay(o.optJSONObject("relay"))
                        clientCache = null
                        activeHost = host
                        wake.value++
                        return@withContext PairResult(true, "Paired with ${o.optString("serverName")}", fp)
                    }
                } catch (e: Exception) {
                    lastError = "${host}: ${e.message}"
                }
            }
            PairResult(false, lastError)
        }

    fun forget() {
        scope.launch { runCatching { post("/api/unpair", JSONObject()) } }
        secure.token = null
        secure.relayKey = null
        settings.update { it.copy(fingerprint = "", hosts = emptyList(), serverName = "", relayUrl = "", relayTopic = "", relayBase = "") }
        socket?.close(1000, "unpaired")
        _status.value = ConnStatus(ConnState.NOT_PAIRED)
    }

    /** Opens a second socket that identifies as the phone (remote desktop only). */
    fun openPhoneSocket(listener: WebSocketListener): WebSocket? {
        val token = secure.token ?: return null
        val req = Request.Builder()
            .url("${baseUrl().replace("https://", "wss://")}/ws?client=phone")
            .header("Authorization", "Bearer $token")
            .build()
        return http().newWebSocket(req, listener)
    }

    companion object {
        private const val TAG = "Connection"
        private val JSON = "application/json".toMediaType()
        private val TUNNEL_RE = Regex("https://[a-z0-9-]+\\.trycloudflare\\.com")
        val deviceName: String get() = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }
}
