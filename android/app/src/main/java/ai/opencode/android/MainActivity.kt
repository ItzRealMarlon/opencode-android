package ai.opencode.android

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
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
        window.statusBarColor = android.graphics.Color.rgb(12, 11, 15)
        window.navigationBarColor = android.graphics.Color.rgb(12, 11, 15)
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
    val runtimeStatus by RuntimeState.status.collectAsState()
    var serverUrl by remember { mutableStateOf(preferences.getString("server", LOCAL_SERVER_URL) ?: LOCAL_SERVER_URL) }
    var password by remember { mutableStateOf("") }
    var workspaceDirectory by remember { mutableStateOf(preferences.getString("directory", "") ?: "") }
    var api by remember { mutableStateOf<OpenCodeApi?>(null) }
    var selected by remember { mutableStateOf<SessionItem?>(null) }
    var draft by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var projectName by remember { mutableStateOf(preferences.getString("project_name", null)) }
    var confirmProjectReplace by remember { mutableStateOf(false) }

    val projectPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                error = null
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    withContext(Dispatchers.IO) { ProjectStorage.import(context, uri) }
                    projectName = androidx.documentfile.provider.DocumentFile.fromTreeUri(context, uri)?.name
                    preferences.edit()
                        .putString("project_uri", uri.toString())
                        .putString("project_name", projectName)
                        .apply()
                    workspaceDirectory = "/workspace"
                } catch (failure: Exception) {
                    error = failure.message ?: "Could not import the selected project folder."
                } finally {
                    busy = false
                }
            }
        }
    }

    fun exportProject() {
        val uri = preferences.getString("project_uri", null)?.let(Uri::parse)
        if (uri == null) {
            error = "Import a project folder before exporting changes."
            return
        }
        scope.launch {
            busy = true
            error = null
            try {
                withContext(Dispatchers.IO) { ProjectStorage.export(context, uri) }
            } catch (failure: Exception) {
                error = failure.message ?: "Could not export project changes."
            } finally {
                busy = false
            }
        }
    }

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

    OpenCodeTheme {
        if (confirmProjectReplace) {
            AlertDialog(
                onDismissRequest = { confirmProjectReplace = false },
                title = { Text("Replace current project?") },
                text = { Text("Export any unexported changes first. Importing another folder replaces the current app copy.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmProjectReplace = false
                        projectPicker.launch(null)
                    }) { Text("Choose folder") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmProjectReplace = false }) { Text("Cancel") }
                },
            )
        }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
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
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground,
                    ),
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
                    projectName = projectName,
                    runtimeStatus = runtimeStatus,
                    busy = busy,
                    error = error,
                    modifier = Modifier.padding(padding),
                    onStartLocal = {
                        serverUrl = LOCAL_SERVER_URL
                        workspaceDirectory = "/workspace"
                        EmbeddedServer.start(context)
                    },
                    onStopLocal = { EmbeddedServer.stop(context) },
                    onImportProject = {
                        if (projectName == null) projectPicker.launch(null) else confirmProjectReplace = true
                    },
                    onExportProject = ::exportProject,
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
    projectName: String?,
    runtimeStatus: RuntimeStatus,
    busy: Boolean,
    error: String?,
    modifier: Modifier = Modifier,
    onStartLocal: () -> Unit,
    onStopLocal: () -> Unit,
    onImportProject: () -> Unit,
    onExportProject: () -> Unit,
    onConnect: () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.height(52.dp),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    contentAlignment = androidx.compose.ui.Alignment.Center,
                ) {
                    Text(
                        "O",
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontSize = 25.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Column {
                Text("OpenCode", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text("Your coding workspace", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                "Connect to a server",
                style = MaterialTheme.typography.headlineSmall,
                fontSize = 28.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "Continue with an OpenCode server. Remote connections must use HTTPS.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("LOCAL SERVER", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text(
                    runtimeStatus.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "The first start downloads about 80 MB and installs OpenCode (${BuildConfig.OPENCODE_VERSION}) plus development tools. Allow about 1 GB free space.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = if (runtimeStatus.phase == RuntimePhase.RUNNING) onStopLocal else onStartLocal,
                        enabled = runtimeStatus.phase != RuntimePhase.SETUP && runtimeStatus.phase != RuntimePhase.STARTING,
                    ) {
                        Text(if (runtimeStatus.phase == RuntimePhase.RUNNING) "Stop server" else "Start local server")
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("PROJECT FILES", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                projectName ?: "No project folder imported",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onImportProject, enabled = !busy) { Text("Import project") }
                TextButton(onClick = onExportProject, enabled = !busy && projectName != null) { Text("Export changes") }
            }
        }
        Text("SERVER ADDRESS", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = serverUrl,
            onValueChange = onServerUrlChange,
            label = { Text("Server URL") },
            placeholder = { Text("https://opencode.example.com") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = workspaceDirectory,
            onValueChange = onWorkspaceDirectoryChange,
            label = { Text("Project directory (optional)") },
            placeholder = { Text("/workspace/project") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = { Text("Server password (optional)") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = onConnect,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(54.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Text(if (busy) "Connecting…" else "Connect", fontWeight = FontWeight.SemiBold)
        }
        Text(
            "Project files are copied into app storage. Export changes to write them back to the selected folder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
