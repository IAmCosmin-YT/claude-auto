package com.claudeauto.core

import com.claudeauto.net.Connection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject

/** One-shot things the car and phone react to (speech, celebrations, media popups). */
sealed interface ChatEvent {
    data class TurnEnded(val success: Boolean, val spoken: String, val text: String) : ChatEvent
    data class Progress(val activity: Activity, val spoken: String) : ChatEvent
    data class MediaArrived(val item: MediaItem) : ChatEvent
    data class PermissionAsked(val request: PermissionRequest) : ChatEvent
    data class Error(val message: String) : ChatEvent
}

data class ActivityState(val activity: Activity = Activity.IDLE, val detail: String = "", val busy: Boolean = false, val since: Long = System.currentTimeMillis())

/**
 * Conversation state mirrored from the PC: messages (with streaming text), what Claude is doing,
 * pending permission prompts, sessions and server info.
 */
class ChatStore(private val connection: Connection) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _activity = MutableStateFlow(ActivityState())
    val activity: StateFlow<ActivityState> = _activity.asStateFlow()

    private val _permission = MutableStateFlow<PermissionRequest?>(null)
    val permission: StateFlow<PermissionRequest?> = _permission.asStateFlow()

    private val _sessions = MutableStateFlow<List<SessionInfo>>(emptyList())
    val sessions: StateFlow<List<SessionInfo>> = _sessions.asStateFlow()

    private val _sessionId = MutableStateFlow("")
    val sessionId: StateFlow<String> = _sessionId.asStateFlow()

    private val _info = MutableStateFlow(ServerInfo())
    val info: StateFlow<ServerInfo> = _info.asStateFlow()

    private val _media = MutableStateFlow<List<MediaItem>>(emptyList())
    val media: StateFlow<List<MediaItem>> = _media.asStateFlow()

    private val _events = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<ChatEvent> = _events.asSharedFlow()

    /** Last time anything happened; the car uses it for automatic idle mode. */
    @Volatile var lastActivityAt = System.currentTimeMillis()
        private set

    init {
        scope.launch { connection.events.collect { handle(it) } }
    }

    fun touch() { lastActivityAt = System.currentTimeMillis() }

    // ---- actions -----------------------------------------------------------------------------

    fun sendPrompt(text: String): Boolean {
        touch()
        return connection.send(JSONObject().put("type", "prompt").put("text", text))
    }

    fun interrupt() = connection.send(JSONObject().put("type", "interrupt"))

    fun answerPermission(allow: Boolean, always: Boolean = false) {
        val p = _permission.value ?: return
        connection.send(JSONObject().put("type", "permission_response").put("requestId", p.requestId).put("allow", allow).put("always", always))
        _permission.value = null
        touch()
    }

    fun selectSession(id: String) { connection.send(JSONObject().put("type", "select_session").put("sessionId", id)) }
    fun newSession() = selectSession("")
    fun refreshSessions() { connection.send(JSONObject().put("type", "list_sessions")) }
    /** Everything the PC has captured (all sessions), newest first, merged into the gallery. */
    fun refreshMedia() {
        scope.launch {
            runCatching { connection.get("/api/media") }.onSuccess { r ->
                mergeMedia(r.optJSONArray("media").objects().mapNotNull { MediaItem.from(it) })
            }
        }
    }

    private fun mergeMedia(items: List<MediaItem>) {
        _media.value = (items + _media.value).distinctBy { it.id }.sortedByDescending { it.createdAt }
    }

    fun refreshHistory() { connection.send(JSONObject().put("type", "get_history")) }

    /** Local-only state for voice capture so the mascot can react before anything is sent. */
    fun setLocalActivity(a: Activity, detail: String = "") {
        _activity.value = ActivityState(a, detail, _activity.value.busy)
        touch()
    }

    fun restoreRemoteActivity() {
        val cur = _activity.value
        if (cur.activity == Activity.LISTENING || cur.activity == Activity.SPEAKING) {
            _activity.value = cur.copy(activity = if (cur.busy) Activity.THINKING else Activity.IDLE)
        }
    }

    // ---- server events -----------------------------------------------------------------------

    private fun handle(o: JSONObject) {
        touch()
        when (o.optString("type")) {
            "hello" -> {
                applyStatus(o.optJSONObject("status"))
                _info.value = _info.value.copy(serverName = o.optString("serverName"))
                refreshSessions()
                refreshMedia()
            }
            "status" -> applyStatus(o.optJSONObject("status"))
            "info" -> o.optJSONObject("info")?.let { applyInfo(it) }
            "session" -> {
                _sessionId.value = o.optString("sessionId")
                refreshSessions()
            }
            "history" -> {
                _sessionId.value = o.optString("sessionId")
                _messages.value = o.optJSONArray("messages").objects().map { ChatMessage.from(it) }
                mergeMedia(_messages.value.flatMap { it.media }.reversed())
            }
            "sessions" -> _sessions.value = o.optJSONArray("sessions").objects().map {
                SessionInfo(it.optString("sessionId"), it.optString("title"), it.optLong("lastModified"), it.optString("gitBranch"))
            }
            "message" -> upsert(ChatMessage.from(o.getJSONObject("message")))
            "delta" -> appendDelta(o.optString("id"), o.optString("text"))
            "state" -> {
                val a = Activity.of(o.optString("activity"))
                val prev = _activity.value
                _activity.value = ActivityState(a, o.optString("detail"), o.optBoolean("busy", prev.busy))
                val spoken = o.optString("spoken")
                if (a != prev.activity || spoken.isNotEmpty()) _events.tryEmit(ChatEvent.Progress(a, spoken))
            }
            "media" -> {
                val item = MediaItem.from(o.getJSONObject("media")) ?: return
                _media.value = listOf(item) + _media.value.filter { it.id != item.id }
                upsert(ChatMessage(id = "media:${item.id}", role = Role.ASSISTANT, text = item.caption, media = listOf(item)))
                _events.tryEmit(ChatEvent.MediaArrived(item))
            }
            "permission_request" -> {
                val p = PermissionRequest(o.optString("requestId"), o.optString("toolName"), o.optString("summary"))
                _permission.value = p
                _events.tryEmit(ChatEvent.PermissionAsked(p))
            }
            "permission_resolved" -> if (_permission.value?.requestId == o.optString("requestId")) _permission.value = null
            "turn_end" -> {
                val ok = o.optBoolean("success")
                _activity.value = ActivityState(if (ok) Activity.DONE else Activity.ERROR, if (ok) "" else o.optString("text").take(120), busy = false)
                _messages.value = _messages.value.map { if (it.streaming) it.copy(streaming = false) else it }
                val auth = o.optString("authProblem")
                if (auth.isNotEmpty()) _info.value = _info.value.copy(authProblem = auth)
                else if (ok) _info.value = _info.value.copy(authProblem = "")
                if (!ok) upsert(ChatMessage(id = "err:${System.currentTimeMillis()}", role = Role.SYSTEM, text = auth.ifEmpty { o.optString("text") }))
                _events.tryEmit(ChatEvent.TurnEnded(ok, o.optString("spoken"), o.optString("text")))
            }
            "error" -> _events.tryEmit(ChatEvent.Error(o.optString("message")))
        }
    }

    private fun applyStatus(s: JSONObject?) {
        s ?: return
        _sessionId.value = s.optString("sessionId")
        s.optJSONObject("activity")?.let {
            _activity.value = ActivityState(Activity.of(it.optString("activity", "idle")), it.optString("detail"), s.optBoolean("busy"))
        }
        val pend = s.optJSONArray("pendingPermissions").objects().firstOrNull()
        _permission.value = pend?.let { PermissionRequest(it.optString("requestId"), it.optString("toolName"), it.optString("summary")) }
        _info.value = _info.value.copy(
            projectDir = s.optString("projectDir"), permissionMode = s.optString("permissionMode"),
            model = s.optString("model"), authProblem = s.optString("authProblem"),
        )
        s.optJSONObject("info")?.let { applyInfo(it) }
    }

    private fun applyInfo(i: JSONObject) {
        _info.value = _info.value.copy(
            model = i.optString("model").ifEmpty { _info.value.model },
            claudeCodeVersion = i.optString("claudeCodeVersion"),
            tools = i.optInt("tools"),
            mcpServers = i.optJSONArray("mcpServers").objects().map { it.optString("name") to it.optString("status") },
        )
    }

    private fun upsert(m: ChatMessage) {
        val list = _messages.value
        val idx = list.indexOfFirst { it.id == m.id }
        _messages.value = (if (idx >= 0) list.toMutableList().also { it[idx] = m } else list + m).takeLast(300)
    }

    private fun appendDelta(id: String, text: String) {
        val list = _messages.value
        val idx = list.indexOfFirst { it.id == id }
        _messages.value = if (idx >= 0) {
            list.toMutableList().also { it[idx] = it[idx].copy(text = it[idx].text + text, streaming = true) }
        } else {
            (list + ChatMessage(id = id, role = Role.ASSISTANT, text = text, streaming = true)).takeLast(300)
        }
    }
}
