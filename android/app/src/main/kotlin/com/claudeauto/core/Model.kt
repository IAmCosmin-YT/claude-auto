package com.claudeauto.core

import org.json.JSONArray
import org.json.JSONObject

/** What Claude Code is doing; drives the mascot animation. Matches activity.js on the PC. */
enum class Activity(val wire: String, val label: String) {
    IDLE("idle", "Ready"),
    LISTENING("listening", "Listening"),
    THINKING("thinking", "Thinking"),
    CODING("coding", "Coding"),
    READING("reading", "Reading"),
    SEARCHING("searching", "Searching"),
    TERMINAL("terminal", "Running a command"),
    BROWSING("browsing", "Browsing the web"),
    MCP("mcp", "Using a tool"),
    SCREENSHOT("screenshot", "Taking a screenshot"),
    RECORDING("recording", "Recording a clip"),
    COMPUTER("computer", "Using the computer"),
    AGENTS("agents", "Directing helpers"),
    PLANNING("planning", "Planning"),
    MEDIA("media", "Sending media"),
    WAITING("waiting", "Needs your OK"),
    SPEAKING("speaking", "Speaking"),
    DONE("done", "Done"),
    ERROR("error", "Problem");

    companion object {
        fun of(wire: String?): Activity = entries.firstOrNull { it.wire == wire } ?: THINKING
    }
}

enum class MediaKind { IMAGE, VIDEO, AUDIO }

data class MediaItem(
    val id: String,
    val kind: MediaKind,
    val mime: String,
    val caption: String,
    val name: String,
    val durationMs: Long,
    val url: String,
    val thumbUrl: String?,
    val createdAt: Long,
) {
    companion object {
        fun from(o: JSONObject): MediaItem? {
            val kind = when (o.optString("kind")) {
                "image" -> MediaKind.IMAGE
                "video" -> MediaKind.VIDEO
                "audio" -> MediaKind.AUDIO
                else -> return null
            }
            return MediaItem(
                id = o.getString("id"), kind = kind, mime = o.optString("mime"),
                caption = o.optString("caption"), name = o.optString("name"),
                durationMs = o.optLong("durationMs"), url = o.getString("url"),
                thumbUrl = o.optString("thumbUrl").takeIf { it.isNotEmpty() && it != "null" },
                createdAt = o.optLong("createdAt", System.currentTimeMillis()),
            )
        }
    }
}

enum class Role { USER, ASSISTANT, TOOL, SYSTEM }

data class ChatMessage(
    val id: String,
    val role: Role,
    val text: String,
    val ts: Long = System.currentTimeMillis(),
    val toolName: String? = null,
    val activity: Activity? = null,
    val media: List<MediaItem> = emptyList(),
    val streaming: Boolean = false,
) {
    companion object {
        fun from(o: JSONObject): ChatMessage {
            val role = when (o.optString("role")) {
                "user" -> Role.USER
                "assistant" -> Role.ASSISTANT
                "tool" -> Role.TOOL
                else -> Role.SYSTEM
            }
            val media = o.optJSONArray("media")?.let { arr -> (0 until arr.length()).mapNotNull { MediaItem.from(arr.getJSONObject(it)) } } ?: emptyList()
            return ChatMessage(
                id = o.optString("id"), role = role, text = o.optString("text"),
                ts = o.optLong("ts", System.currentTimeMillis()),
                toolName = o.optString("toolName").takeIf { it.isNotEmpty() },
                activity = o.optString("activity").takeIf { it.isNotEmpty() }?.let { Activity.of(it) },
                media = media,
            )
        }
    }
}

data class PermissionRequest(val requestId: String, val toolName: String, val summary: String)

data class SessionInfo(val sessionId: String, val title: String, val lastModified: Long, val gitBranch: String)

data class ServerInfo(
    val serverName: String = "",
    val projectDir: String = "",
    val permissionMode: String = "",
    val model: String = "",
    val claudeCodeVersion: String = "",
    val tools: Int = 0,
    val mcpServers: List<Pair<String, String>> = emptyList(),
    val authProblem: String = "",
)

internal fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }
