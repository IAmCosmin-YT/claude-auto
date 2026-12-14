package com.claudeauto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.claudeauto.AppGraph
import com.claudeauto.graph
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

// ---- data ----------------------------------------------------------------------------------------

data class ModelOption(val value: String, val name: String, val description: String, val efforts: List<String>)
data class Profile(val id: String, val name: String)
data class Catalog(
    val models: List<ModelOption> = emptyList(),
    val model: String = "",
    val effort: String = "",
    val email: String = "",
    val organization: String = "",
    val subscription: String = "",
    val profiles: List<Profile> = emptyList(),
    val activeProfile: String = "personal",
    val projectDir: String = "",
    val recentProjects: List<String> = emptyList(),
    val error: String = "",
) {
    /** "Opus 5.5 · high" for the chat header. */
    val label: String get() {
        val def = models.firstOrNull { it.value == "default" }?.description?.substringBefore(" · ")?.takeIf { it.isNotBlank() && it.length < 30 }
        val m = models.firstOrNull { it.value == model }?.name ?: if (model.isEmpty()) (def?.let { "$it (default)" } ?: "Default model") else model
        return if (effort.isEmpty()) m else "$m · $effort"
    }
}

private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { getString(it) }
private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

suspend fun loadCatalog(g: AppGraph, refresh: Boolean = false): Catalog {
    val o = g.connection.get("/api/catalog" + if (refresh) "?refresh=1" else "")
    val acc = o.optJSONObject("account") ?: JSONObject()
    return Catalog(
        models = o.optJSONArray("models").objs().map { ModelOption(it.optString("value"), it.optString("name"), it.optString("description"), it.optJSONArray("efforts").strings()) },
        model = o.optString("model"), effort = o.optString("effort"),
        email = acc.optString("email"), organization = acc.optString("organization"), subscription = acc.optString("subscription"),
        profiles = o.optJSONArray("profiles").objs().map { Profile(it.optString("id"), it.optString("name")) },
        activeProfile = o.optString("activeProfile", "personal"),
        projectDir = o.optString("projectDir"), recentProjects = o.optJSONArray("recentProjects").strings(),
        error = o.optString("error"),
    )
}

@Composable
private fun FullDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(nightBrush)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = C.Snow) }
                Text(title, color = C.Snow, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

// ---- chats ---------------------------------------------------------------------------------------

private data class ChatRow(val id: String, val title: String, val lastModified: Long, val cwd: String, val branch: String)

/** Every conversation, in this folder or across all folders. Picking one from another folder switches to it. */
@Composable
fun ChatsDialog(onDismiss: () -> Unit) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    val current by g.chat.sessionId.collectAsState()
    var all by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<ChatRow>?>(null) }
    var folder by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(all) {
        rows = null
        runCatching {
            val o = g.connection.get("/api/sessions" + if (all) "?all=1" else "")
            folder = o.optString("projectDir")
            o.optJSONArray("sessions").objs().map { ChatRow(it.optString("sessionId"), it.optString("title"), it.optLong("lastModified"), it.optString("cwd"), it.optString("gitBranch")) }
        }.onSuccess { rows = it; error = "" }.onFailure { error = it.message ?: "Could not load chats"; rows = emptyList() }
    }
    FullDialog("Chats", onDismiss) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(!all, { all = false }, { Text("This folder") })
            FilterChip(all, { all = true }, { Text("All folders") })
            Spacer(Modifier.weight(1f))
            Button(onClick = { g.chat.newSession(); onDismiss() }) { Icon(Icons.Filled.Add, null, Modifier.size(18.dp)); Text(" New chat") }
        }
        if (folder.isNotEmpty() && !all) Text(folder, color = C.Muted, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        if (error.isNotEmpty()) Text(error, color = C.Red, modifier = Modifier.padding(16.dp))
        val list = rows
        if (list == null) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = C.Claude) }
        else if (list.isEmpty() && error.isEmpty()) Text("No chats yet.", color = C.Muted, modifier = Modifier.padding(16.dp))
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list, key = { it.id }) { r ->
                val selected = r.id == current
                Column(
                    Modifier.fillMaxWidth()
                        .background(if (selected) C.Claude.copy(alpha = 0.22f) else C.Card, RoundedCornerShape(14.dp))
                        .clickable {
                            scope.launch {
                                // A chat from another folder: move Claude Code to that folder first.
                                if (r.cwd.isNotEmpty() && !r.cwd.equals(folder, ignoreCase = true)) {
                                    runCatching { g.connection.post("/api/settings", JSONObject().put("projectDir", r.cwd).put("keepSession", true)) }
                                }
                                g.chat.selectSession(r.id)
                                onDismiss()
                            }
                        }
                        .padding(14.dp),
                ) {
                    Text(r.title.ifEmpty { "Untitled" }, color = C.Snow, fontSize = 15.sp, maxLines = 2, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    val meta = buildList {
                        add(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(r.lastModified)))
                        if (all && r.cwd.isNotEmpty()) add(r.cwd.substringAfterLast('\\').substringAfterLast('/'))
                        if (r.branch.isNotEmpty()) add(r.branch)
                    }.joinToString(" · ")
                    Text(meta, color = C.Muted, fontSize = 12.sp)
                }
            }
        }
    }
}

// ---- model + effort ------------------------------------------------------------------------------

private val EFFORT_LABELS = mapOf("low" to "Low", "medium" to "Medium", "high" to "High", "xhigh" to "Extra high", "max" to "Max")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelDialog(initial: Catalog?, onDismiss: () -> Unit, onChanged: (Catalog) -> Unit) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var cat by remember { mutableStateOf(initial) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { runCatching { loadCatalog(g) }.onSuccess { cat = it }.onFailure { msg = it.message ?: "" } }
    fun save(model: String? = null, effort: String? = null) {
        scope.launch {
            val body = JSONObject()
            model?.let { body.put("model", if (it == "default") "" else it) }
            effort?.let { body.put("effort", it) }
            msg = runCatching { g.connection.post("/api/settings", body); "Applies from your next message" }.getOrElse { it.message ?: "failed" }
            runCatching { loadCatalog(g) }.onSuccess { cat = it; onChanged(it) }
        }
    }
    FullDialog("Model and effort", onDismiss) {
        val c = cat
        if (c == null) { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = C.Claude) }; return@FullDialog }
        val selected = c.models.firstOrNull { it.value == c.model } ?: c.models.firstOrNull { it.value == "default" }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            item {
                Text("Effort", color = C.Snow, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("How hard Claude thinks before answering. Higher is slower and uses more of your plan.", color = C.Muted, fontSize = 12.sp)
                val levels = selected?.efforts?.takeIf { it.isNotEmpty() } ?: listOf("low", "medium", "high", "xhigh", "max")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                    FilterChip(c.effort.isEmpty(), { save(effort = "") }, { Text("Default") })
                    levels.forEach { e -> FilterChip(c.effort == e, { save(effort = e) }, { Text(EFFORT_LABELS[e] ?: e) }) }
                }
                if (msg.isNotEmpty()) Text(msg, color = C.Muted, fontSize = 12.sp)
                if (c.error.isNotEmpty()) Text(c.error, color = C.Red, fontSize = 12.sp)
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = C.CardHi)
                Text("Model", color = C.Snow, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            items(c.models, key = { it.value }) { m ->
                val on = m == selected
                Row(Modifier.fillMaxWidth().clickable { save(model = m.value) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(on, { save(model = m.value) })
                    Column(Modifier.weight(1f)) {
                        Text(m.name, color = C.Snow, fontSize = 15.sp)
                        if (m.description.isNotEmpty()) Text(m.description, color = C.Muted, fontSize = 12.sp, maxLines = 2)
                    }
                }
            }
        }
    }
}

// ---- project folder ------------------------------------------------------------------------------

@Composable
fun FolderDialog(current: String, recent: List<String>, onDismiss: () -> Unit, onPicked: () -> Unit) {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf(current) }
    var parent by remember { mutableStateOf<String?>(null) }
    var folders by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var msg by remember { mutableStateOf("") }
    LaunchedEffect(path) {
        folders = null
        runCatching { g.connection.get("/api/folders?path=" + java.net.URLEncoder.encode(path, "UTF-8")) }
            .onSuccess { o ->
                parent = if (o.isNull("parent")) null else o.optString("parent")
                folders = o.optJSONArray("folders").objs().map { it.optString("name") to it.optString("path") }
                msg = ""
            }
            .onFailure { msg = it.message ?: "Cannot open that folder"; folders = emptyList() }
    }
    FullDialog("Project folder", onDismiss) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Text("Claude Code works in this folder on the PC. Its chats, CLAUDE.md and project settings come with it.", color = C.Muted, fontSize = 12.sp)
            if (recent.isNotEmpty()) {
                Text("Recent", color = C.Snow, fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp))
                recent.take(5).forEach { r -> Text(r, color = if (r == current) C.ClaudeLight else C.Snow, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().clickable { path = r }.padding(vertical = 6.dp)) }
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(path.ifEmpty { "This PC" }, color = C.Snow, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2)
                if (path.isNotEmpty()) Button(onClick = {
                    scope.launch {
                        msg = runCatching { g.connection.post("/api/settings", JSONObject().put("projectDir", path)); onPicked(); onDismiss(); "" }.getOrElse { it.message ?: "failed" }
                    }
                }) { Text("Use this folder") }
            }
            if (msg.isNotEmpty()) Text(msg, color = C.Red, fontSize = 12.sp)
        }
        val list = folders
        if (list == null) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = C.Claude) }
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            parent?.let { p -> item { FolderRow("..", "Up") { path = p } } }
            items(list, key = { it.second }) { (name, p) -> FolderRow(name, null) { path = p } }
        }
    }
}

@Composable
private fun FolderRow(name: String, sub: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.Folder, null, tint = C.Gold, modifier = Modifier.size(20.dp))
        Text(name, color = C.Snow, fontSize = 15.sp, modifier = Modifier.padding(start = 12.dp).weight(1f), maxLines = 1)
        if (sub != null) Text(sub, color = C.Muted, fontSize = 12.sp)
    }
}

// ---- settings card: account, model, folder -------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClaudeSetupCard() {
    val g = LocalContext.current.graph
    val scope = rememberCoroutineScope()
    var cat by remember { mutableStateOf<Catalog?>(null) }
    var msg by remember { mutableStateOf("") }
    var showModel by remember { mutableStateOf(false) }
    var showFolder by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    suspend fun reload(refresh: Boolean = false) { runCatching { loadCatalog(g, refresh) }.onSuccess { cat = it }.onFailure { msg = it.message ?: "" } }
    LaunchedEffect(Unit) { reload() }
    fun account(body: JSONObject, done: String) {
        scope.launch {
            msg = runCatching { g.connection.post("/api/accounts", body); done }.getOrElse { it.message ?: "failed" }
            reload(refresh = true)
        }
    }

    Card(title = "Claude Code setup") {
        val c = cat
        if (c == null) { Text(if (msg.isEmpty()) "Loading…" else msg, color = C.Muted); return@Card }
        Text("Account", color = C.Snow, fontSize = 15.sp)
        c.profiles.forEach { p ->
            val active = p.id == c.activeProfile
            Row(Modifier.fillMaxWidth().clickable(enabled = !active) { account(JSONObject().put("action", "switch").put("id", p.id), "Switched to ${p.name}. New chats use this account.") }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(active, { if (!active) account(JSONObject().put("action", "switch").put("id", p.id), "Switched to ${p.name}") })
                Column(Modifier.weight(1f)) {
                    Text(p.name, color = C.Snow, fontSize = 14.sp)
                    if (active) Text(
                        if (c.email.isNotEmpty()) listOf(c.email, c.subscription).filter { it.isNotEmpty() }.joinToString(" · ") else "Not signed in",
                        color = if (c.email.isNotEmpty()) C.Muted else C.Gold, fontSize = 12.sp,
                    )
                }
                if (active) TextButton(onClick = { account(JSONObject().put("action", "login").put("id", p.id), "A sign-in window opened on the PC. Finish it there or in the Desktop tab.") }) { Text("Sign in on PC") }
                else if (p.id != "personal") TextButton(onClick = { account(JSONObject().put("action", "remove").put("id", p.id), "Removed ${p.name}") }) { Text("Remove", color = C.Red) }
            }
        }
        if (adding) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(newName, { newName = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Name, e.g. Team") })
                Button(onClick = { account(JSONObject().put("action", "add").put("name", newName.ifBlank { "Team" }), "Account added. A sign-in window opened on the PC: sign in with your team account there (or from the Desktop tab), then switch to it here."); adding = false; newName = "" }, modifier = Modifier.padding(start = 8.dp)) { Text("Add") }
            }
        } else OutlinedButton(onClick = { adding = true }) { Text("Add account (e.g. team)") }
        Text("Each extra account has its own Claude Code login; your skills, plugins and MCP servers are copied into it.", color = C.Muted, fontSize = 12.sp)

        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = C.CardHi)
        Row(Modifier.fillMaxWidth().clickable { showModel = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Model and effort", color = C.Snow, fontSize = 15.sp); Text(c.label, color = C.Muted, fontSize = 12.sp) }
            Text("Change", color = C.ClaudeLight)
        }
        Row(Modifier.fillMaxWidth().clickable { showFolder = true }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Project folder", color = C.Snow, fontSize = 15.sp); Text(c.projectDir.ifEmpty { "Not set" }, color = C.Muted, fontSize = 12.sp, maxLines = 2) }
            Text("Change", color = C.ClaudeLight)
        }
        if (msg.isNotEmpty()) Text(msg, color = C.Muted, fontSize = 12.sp)
    }
    if (showModel) ModelDialog(cat, onDismiss = { showModel = false }) { cat = it }
    if (showFolder) cat?.let { c -> FolderDialog(c.projectDir, c.recentProjects, onDismiss = { showFolder = false }) { scope.launch { reload() }; msg = "Folder changed. A new chat starts there." } }
}

/** Small header chip in the chat: "Opus 5.5 · high", opens the picker. */
@Composable
fun ModelChip(onClick: () -> Unit, label: String) {
    Text(
        label, color = C.ClaudeLight, fontSize = 12.sp, maxLines = 1,
        modifier = Modifier.background(Color(0x33D97757), RoundedCornerShape(50)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
    )
}
