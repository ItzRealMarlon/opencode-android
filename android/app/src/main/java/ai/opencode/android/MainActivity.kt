package ai.opencode.android

import android.os.Bundle
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.Base64

private const val LOCAL_SERVER_URL = "http://127.0.0.1:4096"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { OpenCodeApp() }
    }
}

private data class SessionItem(
    val id: String,
    val title: String,
)

private data class ChatItem(
    val id: String,
    val role: String,
    val text: String,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OpenCodeApp() {
    val context = LocalContext.current
    val preferences = remember { context.getSharedPreferences("opencode", 0) }
    val scope = rememberCoroutineScope()
    val sessions = remember { mutableStateListOf<SessionItem>() }
    val messages = remember { mutableStateListOf<ChatItem>() }
    var serverUrl by remember { mutableStateOf(preferences.getString("server", LOCAL_SERVER_URL) ?: LOCAL_SERVER_URL) }
    var password by remember { mutableStateOf("") }
    var workspaceDirectory by remember { mutableStateOf(preferences.getString("directory", "") ?: "") }
    var api by remember { mutableStateOf<OpenCodeApi?>(null) }
    var selected by remember { mutableStateOf<SessionItem?>(null) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun loadSessions(client: OpenCodeApi) {
        scope.launch {
            busy = true
            error = null
            try {
                val result = withContext(Dispatchers.IO) { client.sessions() }
                sessions.clear()
                sessions.addAll(result)
            } catch (failure: Exception) {
                error = failure.message ?: "Could not load sessions."
            } finally {
                busy = false
            }
        }
    }

    fun loadMessages(client: OpenCodeApi, session: SessionItem) {
        scope.launch {
            busy = true
            error = null
            try {
                val result = withContext(Dispatchers.IO) { client.messages(session.id) }
                messages.clear()
                messages.addAll(result)
            } catch (failure: Exception) {
                error = failure.message ?: "Could not load messages."
            } finally {
                busy = false
            }
        }
    }

    fun startLocalServer() {
        scope.launch {
            busy = true
            error = null
            try {
                TermuxServer.start(context, workspaceDirectory.ifBlank { "/storage/emulated/0/Documents" })
                val client = OpenCodeApi(LOCAL_SERVER_URL, password)
                var sessionsResult: List<SessionItem>? = null
                var lastFailure: Exception? = null
                for (attempt in 0 until 40) {
                    try {
                        sessionsResult = withContext(Dispatchers.IO) { client.sessions() }
                        break
                    } catch (failure: Exception) {
                        lastFailure = failure
                        kotlinx.coroutines.delay(1500)
                    }
                }
                val result = sessionsResult
                    ?: throw IllegalStateException(lastFailure?.message ?: "The local server did not start.")
                api = client
                sessions.clear()
                sessions.addAll(result)
                preferences.edit()
                    .putString("server", LOCAL_SERVER_URL)
                    .putString("directory", workspaceDirectory.trim())
                    .apply()
            } catch (failure: Exception) {
                error = if (failure is SecurityException) {
                    "Check OpenCode's Run commands in Termux permission and allow external commands in Termux settings."
                } else {
                    failure.message ?: "Could not start the local server."
                }
            } finally {
                busy = false
            }
        }
    }

    val runCommandPermission = "com.termux.permission.RUN_COMMAND"
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startLocalServer()
        else error = "Grant OpenCode the Run commands in Termux permission in Android app settings."
    }

    fun requestLocalServerStart() {
        if (!TermuxServer.isInstalled(context)) {
            error = "Install Termux and prepare the local OpenCode server first. See the Android README."
            return
        }
        if (ContextCompat.checkSelfPermission(context, runCommandPermission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            permissionLauncher.launch(runCommandPermission)
            return
        }
        startLocalServer()
    }

    MaterialTheme {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(selected?.title ?: "OpenCode") },
                    navigationIcon = {
                        if (selected != null) {
                            TextButton(onClick = {
                                selected = null
                                messages.clear()
                            }) { Text("Sessions") }
                        }
                    },
                    actions = {
                        if (api != null) {
                            TextButton(onClick = {
                                api = null
                                selected = null
                                sessions.clear()
                                messages.clear()
                            }) { Text("Disconnect") }
                        }
                    },
                )
            },
        ) { padding ->
            if (api == null) {
                ConnectionScreen(
                    serverUrl = serverUrl,
                    onServerUrlChange = { serverUrl = it },
                    password = password,
                    onPasswordChange = { password = it },
                    workspaceDirectory = workspaceDirectory,
                    onWorkspaceDirectoryChange = { workspaceDirectory = it },
                    busy = busy,
                    error = error,
                    modifier = Modifier.padding(padding),
                    onConnect = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                val normalized = serverUrl.trim().trimEnd('/')
                                val uri = URI(normalized)
                                val localHttp = uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost")
                                require(
                                    (uri.scheme == "https" || localHttp) &&
                                        !uri.host.isNullOrBlank() &&
                                        uri.userInfo == null &&
                                        uri.query == null &&
                                        uri.fragment == null &&
                                        (workspaceDirectory.isBlank() || workspaceDirectory.trim().startsWith("/")),
                                ) {
                                    "Use HTTPS or local HTTP, and enter an absolute project directory."
                                }
                                val client = OpenCodeApi(normalized, password)
                                val result = withContext(Dispatchers.IO) { client.sessions() }
                                api = client
                                sessions.clear()
                                sessions.addAll(result)
                                preferences.edit()
                                    .putString("server", normalized)
                                    .putString("directory", workspaceDirectory.trim())
                                    .apply()
                            } catch (failure: Exception) {
                                error = failure.message ?: "Could not connect to the server."
                            } finally {
                                busy = false
                            }
                        }
                    },
                    onStartLocal = { requestLocalServerStart() },
                )
            } else if (selected == null) {
                SessionListScreen(
                    sessions = sessions,
                    busy = busy,
                    error = error,
                    modifier = Modifier.padding(padding),
                    onRefresh = { loadSessions(api!!) },
                    onCreate = {
                        scope.launch {
                            busy = true
                            error = null
                            try {
                                val created = withContext(Dispatchers.IO) {
                                    api!!.createSession(workspaceDirectory.trim())
                                }
                                sessions.add(0, created)
                                selected = created
                                loadMessages(api!!, created)
                            } catch (failure: Exception) {
                                error = failure.message ?: "Could not create a session."
                                busy = false
                            }
                        }
                    },
                    onSelect = { session ->
                        selected = session
                        loadMessages(api!!, session)
                    },
                )
            } else {
                ConversationScreen(
                    messages = messages,
                    draft = draft,
                    onDraftChange = { draft = it },
                    busy = busy,
                    error = error,
                    modifier = Modifier.padding(padding),
                    onRefresh = { loadMessages(api!!, selected!!) },
                    onSend = {
                        val text = draft.trim()
                        if (text.isNotEmpty()) {
                            scope.launch {
                                busy = true
                                error = null
                                try {
                                    withContext(Dispatchers.IO) { api!!.prompt(selected!!.id, text) }
                                    draft = ""
                                    loadMessages(api!!, selected!!)
                                } catch (failure: Exception) {
                                    error = failure.message ?: "Could not send the message."
                                    busy = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ConnectionScreen(
    serverUrl: String,
    onServerUrlChange: (String) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    workspaceDirectory: String,
    onWorkspaceDirectoryChange: (String) -> Unit,
    busy: Boolean,
    error: String?,
    modifier: Modifier = Modifier,
    onConnect: () -> Unit,
    onStartLocal: () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Connect to OpenCode running on this device", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text("Start a local server with Termux, or connect to a server that is already running. Remote servers must use HTTPS.")
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = serverUrl,
            onValueChange = onServerUrlChange,
            label = { Text("Server URL") },
            placeholder = { Text("http://127.0.0.1:4096") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = workspaceDirectory,
            onValueChange = onWorkspaceDirectoryChange,
            label = { Text("Project directory on the server (optional)") },
            placeholder = { Text("/storage/emulated/0/Documents/MyProject") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text("Server password (optional)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(20.dp))
        Button(onClick = onConnect, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Connecting…" else "Connect")
        }
        Spacer(Modifier.height(8.dp))
        Button(onClick = onStartLocal, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (busy) "Starting local server…" else "Start local server in Termux")
        }
    }
}

@Composable
private fun SessionListScreen(
    sessions: List<SessionItem>,
    busy: Boolean,
    error: String?,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit,
    onCreate: () -> Unit,
    onSelect: (SessionItem) -> Unit,
) {
    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onRefresh, enabled = !busy) { Text("Refresh") }
            Button(onClick = onCreate, enabled = !busy) { Text("New session") }
        }
        if (busy) Text("Loading…", modifier = Modifier.padding(12.dp))
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(12.dp))
        if (sessions.isEmpty() && !busy) {
            Text("No sessions yet. Create one to start chatting.", modifier = Modifier.padding(12.dp))
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(sessions, key = { it.id }) { session ->
                Card(onClick = { onSelect(session) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text(session.title, style = MaterialTheme.typography.titleMedium)
                        Text(session.id, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationScreen(
    messages: List<ChatItem>,
    draft: String,
    onDraftChange: (String) -> Unit,
    busy: Boolean,
    error: String?,
    modifier: Modifier = Modifier,
    onRefresh: () -> Unit,
    onSend: () -> Unit,
) {
    Column(modifier = modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onRefresh, enabled = !busy) { Text("Refresh") }
        }
        if (busy) Text("Working…", modifier = Modifier.padding(horizontal = 8.dp))
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(8.dp))
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(messages, key = { it.id }) { message ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        Text(message.role, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(message.text)
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = draft,
                onValueChange = onDraftChange,
                label = { Text("Message") },
                modifier = Modifier.weight(1f),
                maxLines = 4,
            )
            Button(onClick = onSend, enabled = !busy && draft.isNotBlank()) { Text("Send") }
        }
    }
}

private class OpenCodeApi(
    private val baseUrl: String,
    password: String,
) {
    private val authorization = if (password.isBlank()) {
        null
    } else {
        "Basic " + Base64.getEncoder().encodeToString("opencode:$password".toByteArray())
    }

    fun sessions(): List<SessionItem> {
        val data = request("GET", "/api/session?limit=50&order=desc").getJSONArray("data")
        return (0 until data.length()).map { index ->
            val session = data.getJSONObject(index)
            SessionItem(
                id = session.getString("id"),
                title = session.optString("title").takeIf { it.isNotBlank() } ?: "New session",
            )
        }
    }

    fun createSession(directory: String): SessionItem {
        val payload = if (directory.isBlank()) JSONObject() else {
            JSONObject().put("location", JSONObject().put("directory", directory))
        }
        val session = request("POST", "/api/session", payload).getJSONObject("data")
        return SessionItem(
            id = session.getString("id"),
            title = session.optString("title").takeIf { it.isNotBlank() } ?: "New session",
        )
    }

    fun messages(sessionId: String): List<ChatItem> {
        val encodedId = java.net.URLEncoder.encode(sessionId, Charsets.UTF_8.name())
        val data = request("GET", "/api/session/$encodedId/message?limit=100&order=asc").getJSONArray("data")
        return (0 until data.length()).mapNotNull { index -> renderMessage(data.getJSONObject(index)) }
    }

    fun prompt(sessionId: String, text: String) {
        val encodedId = java.net.URLEncoder.encode(sessionId, Charsets.UTF_8.name())
        request("POST", "/api/session/$encodedId/prompt", JSONObject().put("text", text))
    }

    private fun renderMessage(message: JSONObject): ChatItem? {
        val type = message.optString("type")
        val text = when (type) {
            "user", "synthetic", "system", "skill" -> message.optString("text")
            "assistant" -> {
                val content = message.optJSONArray("content") ?: JSONArray()
                (0 until content.length()).mapNotNull { index ->
                    val part = content.getJSONObject(index)
                    when (part.optString("type")) {
                        "text" -> part.optString("text").takeIf { it.isNotBlank() }
                        "tool" -> "[${part.optString("name")} tool]"
                        else -> null
                    }
                }.joinToString("\n")
            }
            "shell" -> listOf(message.optString("command"), message.optString("output"))
                .filter { it.isNotBlank() }
                .joinToString("\n")
            else -> ""
        }.trim()
        if (text.isBlank()) return null
        return ChatItem(
            id = message.getString("id"),
            role = if (type == "assistant") message.optString("agent", "assistant") else type,
            text = text,
        )
    }

    private fun request(method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 10_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("Accept", "application/json")
        authorization?.let { connection.setRequestProperty("Authorization", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { output -> output.write(body.toString().toByteArray()) }
        }
        try {
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) {
                val detail = runCatching { JSONObject(response).optString("message") }.getOrNull()
                throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: "Server returned HTTP $status.")
            }
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }
}

private object TermuxServer {
    fun isInstalled(context: Context) = try {
        context.packageManager.getPackageInfo("com.termux", 0)
        true
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
        false
    }

    fun start(context: Context, directory: String) {
        val run = "export PATH=\"\$HOME/.bun/bin:\$PATH\"; cd ${quote(directory)} && " +
            "exec opencode serve --hostname 127.0.0.1 --port 4096"
        val intent = Intent("com.termux.RUN_COMMAND")
            .setComponent(ComponentName("com.termux", "com.termux.app.RunCommandService"))
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra(
                "com.termux.RUN_COMMAND_ARGUMENTS",
                arrayOf("-lc", "proot-distro login debian -- bash -lc ${quote(run)}"),
            )
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
        context.startService(intent)
    }

    private fun quote(value: String) = "'${value.replace("'", "'\\''")}'"

}
