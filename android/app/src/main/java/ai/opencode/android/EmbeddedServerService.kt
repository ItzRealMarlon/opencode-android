package ai.opencode.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import android.system.Os
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.EnumSet
import java.util.zip.ZipInputStream

internal enum class RuntimePhase {
    STOPPED,
    SETUP,
    STARTING,
    RUNNING,
    ERROR,
}

internal data class RuntimeStatus(
    val phase: RuntimePhase = RuntimePhase.STOPPED,
    val detail: String = "The on-device server is stopped.",
)

internal object RuntimeState {
    private val mutableStatus = MutableStateFlow(RuntimeStatus())
    val status = mutableStatus.asStateFlow()

    fun update(phase: RuntimePhase, detail: String) {
        mutableStatus.value = RuntimeStatus(phase, detail)
    }
}

internal object EmbeddedServer {
    fun start(context: android.content.Context) {
        context.startForegroundService(Intent(context, EmbeddedServerService::class.java).apply {
            action = EmbeddedServerService.ACTION_START
        })
    }

    fun stop(context: android.content.Context) {
        context.startService(Intent(context, EmbeddedServerService::class.java).apply {
            action = EmbeddedServerService.ACTION_STOP
        })
    }
}

class EmbeddedServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var serverProcess: Process? = null
    @Volatile
    private var activeProcess: Process? = null
    private var setupJob: kotlinx.coroutines.Job? = null
    private val serverOutput = StringBuilder()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopServer()
            else -> startServer()
        }
        return START_STICKY
    }

    private fun startServer() {
        if (serverProcess?.isAlive == true || setupJob?.isActive == true) return
        startForegroundCompat(notification("Preparing the local OpenCode server"))
        setupJob = scope.launch {
            try {
                RuntimeState.update(RuntimePhase.SETUP, "Preparing the local Linux runtime…")
                val rootfs = ensureRootfs()
                ensureBun(rootfs)
                installOpenCode(rootfs)
                RuntimeState.update(RuntimePhase.STARTING, "Starting OpenCode on this device…")
                serverProcess = startGuest(rootfs, "/opt/opencode/bin/opencode", "serve", "--hostname", "127.0.0.1", "--port", SERVER_PORT.toString())
                updateNotification("OpenCode server is starting")
                waitUntilReady()
                RuntimeState.update(RuntimePhase.RUNNING, "OpenCode is running at http://127.0.0.1:$SERVER_PORT")
                updateNotification("OpenCode server is running")
                serverProcess?.waitFor()
                if (RuntimeState.status.value.phase == RuntimePhase.RUNNING) {
                    RuntimeState.update(RuntimePhase.ERROR, "The OpenCode server stopped unexpectedly.")
                }
            } catch (failure: Exception) {
                if (failure is CancellationException) throw failure
                if (RuntimeState.status.value.phase == RuntimePhase.STOPPED) return@launch
                RuntimeState.update(RuntimePhase.ERROR, failure.message ?: "Could not start the OpenCode server.")
                updateNotification("OpenCode server failed")
                serverProcess?.destroyForcibly()
                serverProcess = null
            }
        }
    }

    private fun stopServer() {
        setupJob?.cancel()
        activeProcess?.destroyForcibly()
        serverProcess?.destroyForcibly()
        activeProcess = null
        serverProcess = null
        RuntimeState.update(RuntimePhase.STOPPED, "The on-device server is stopped.")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun ensureRootfs(): File {
        currentCoroutineContext().ensureActive()
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
            ?: error("This device needs a 64-bit ARM or x86_64 processor.")
        val metadata = rootfsMetadata(abi)
        val runtime = File(filesDir, "runtime")
        val rootfs = File(runtime, "debian-$abi")
        val marker = File(rootfs, ".opencode-rootfs")
        if (marker.isFile && marker.readText() == metadata.sha256) {
            val workspace = File(rootfs, "workspace")
            check(workspace.mkdirs() || workspace.isDirectory) { "Could not prepare the Linux project directory." }
            return rootfs
        }

        val archive = File(runtime, "debian-$abi.tar.gz")
        runtime.mkdirs()
        download(metadata.url, archive, metadata.sha256, metadata.size) { downloaded, total ->
            RuntimeState.update(
                RuntimePhase.SETUP,
                "Downloading Debian runtime: ${downloaded / 1_048_576} / ${total / 1_048_576} MB",
            )
        }
        currentCoroutineContext().ensureActive()

        val temporary = File(runtime, "debian-$abi.tmp")
        temporary.deleteRecursively()
        temporary.mkdirs()
        RuntimeState.update(RuntimePhase.SETUP, "Installing the isolated Linux runtime…")
        extractRootfs(archive, temporary)
        currentCoroutineContext().ensureActive()
        markerFor(temporary).writeText(metadata.sha256)
        rootfs.deleteRecursively()
        check(temporary.renameTo(rootfs)) { "Could not finish installing the Linux runtime." }
        val workspace = File(rootfs, "workspace")
        check(workspace.mkdirs() || workspace.isDirectory) { "Could not prepare the Linux project directory." }
        archive.delete()
        return rootfs
    }

    private suspend fun ensureBun(rootfs: File) {
        currentCoroutineContext().ensureActive()
        val bun = File(rootfs, "usr/local/bin/bun")
        val version = File(rootfs, "usr/local/bin/.bun-version")
        if (bun.isFile && version.isFile && version.readText() == BUN_VERSION) return

        val metadata = bunMetadata()
        val archive = File(filesDir, "runtime/bun-$BUN_VERSION.zip")
        download(metadata.url, archive, metadata.sha256, metadata.size) { downloaded, total ->
            RuntimeState.update(
                RuntimePhase.SETUP,
                "Downloading Bun: ${downloaded / 1_048_576} / ${total / 1_048_576} MB",
            )
        }
        currentCoroutineContext().ensureActive()
        RuntimeState.update(RuntimePhase.SETUP, "Installing Bun…")
        bun.parentFile?.mkdirs()
        ZipInputStream(BufferedInputStream(FileInputStream(archive))).use { zip ->
            var found = false
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name.substringAfterLast('/') == "bun" && !entry.isDirectory) {
                    check(!found) { "Bun archive contains multiple binaries." }
                    bun.outputStream().use { zip.copyTo(it) }
                    found = true
                }
                zip.closeEntry()
            }
            check(found) { "The downloaded Bun archive did not contain its executable." }
        }
        Os.chmod(bun.absolutePath, 493)
        version.writeText(BUN_VERSION)
        archive.delete()
    }

    private suspend fun installOpenCode(rootfs: File) {
        val marker = File(rootfs, "root/.opencode-cli-version")
        if (marker.isFile && marker.readText() == BuildConfig.OPENCODE_VERSION) return

        RuntimeState.update(RuntimePhase.SETUP, "Installing OpenCode and development tools…")
        runGuest(
            rootfs,
            "/usr/bin/apt-get",
            "-o",
            "Acquire::http::Timeout=30",
            "-o",
            "Acquire::https::Timeout=30",
            "update",
        )
        runGuest(
            rootfs,
            "/usr/bin/apt-get",
            "install",
            "-y",
            "--no-install-recommends",
            "ca-certificates",
            "build-essential",
            "curl",
            "git",
            "nodejs",
            "npm",
            "python3",
            "ripgrep",
        )
        runGuest(
            rootfs,
            "/usr/bin/npm",
            "install",
            "--global",
            "--no-audit",
            "--no-fund",
            "@opencode/cli@${BuildConfig.OPENCODE_VERSION}",
        )
        runGuest(rootfs, "/usr/bin/npm", "cache", "clean", "--force")
        runGuest(rootfs, "/usr/bin/apt-get", "clean")
        marker.parentFile?.mkdirs()
        marker.writeText(BuildConfig.OPENCODE_VERSION)
    }

    private suspend fun runGuest(rootfs: File, vararg command: String) = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(*prootCommand(rootfs, *command))
            .redirectErrorStream(true)
            .apply { configureGuestEnvironment(environment()) }
            .start()
        activeProcess = process
        try {
            val output = StringBuilder()
            process.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line ->
                    output.append(line).append('\n')
                    if (output.length > 4_000) output.delete(0, output.length - 4_000)
                }
            }
            val exit = process.waitFor()
            check(exit == 0) {
                output.toString().takeLast(1200).ifBlank { "Runtime setup command failed with exit code $exit." }
            }
        } finally {
            activeProcess = null
        }
    }

    private fun startGuest(rootfs: File, vararg command: String): Process =
        ProcessBuilder(*prootCommand(rootfs, *command))
            .redirectErrorStream(true)
            .apply { configureGuestEnvironment(environment()) }
            .start()
            .also { process ->
                synchronized(serverOutput) { serverOutput.setLength(0) }
                activeProcess = process
                scope.launch {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(serverOutput) {
                                serverOutput.append(line).append('\n')
                                if (serverOutput.length > 4_000) {
                                    serverOutput.delete(0, serverOutput.length - 4_000)
                                }
                            }
                        }
                    }
                }
            }

    private fun prootCommand(rootfs: File, vararg command: String): Array<String> {
        val workspace = ProjectStorage.workspace(this)
        val proot = File(applicationInfo.nativeLibraryDir, "libproot.so")
        check(proot.canExecute()) { "The included Android process runtime is missing." }
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val dnsServers = connectivity.activeNetwork?.let { connectivity.getLinkProperties(it)?.dnsServers }.orEmpty()
        check(dnsServers.isNotEmpty()) { "Connect to the internet before starting the local server." }
        val resolvConf = File(filesDir, "runtime/resolv.conf")
        resolvConf.parentFile?.mkdirs()
        resolvConf.writeText(dnsServers.joinToString("\n") { "nameserver ${it.hostAddress.substringBefore('%')}" } + "\n")
        return buildList {
            add(proot.absolutePath)
            addAll(listOf("--link2symlink", "-0", "-r", rootfs.absolutePath))
            addAll(listOf("-b", "/dev", "-b", "/proc", "-b", "/sys"))
            addAll(listOf("-b", "${resolvConf.absolutePath}:/etc/resolv.conf"))
            addAll(listOf("-b", "${workspace.absolutePath}:/workspace", "-w", "/workspace"))
            addAll(command)
        }.toTypedArray()
    }

    private fun configureGuestEnvironment(environment: MutableMap<String, String>) {
        environment["HOME"] = "/root"
        environment["PATH"] = "/opt/opencode/bin:/usr/local/bin:/usr/bin:/bin"
        environment["npm_config_prefix"] = "/opt/opencode"
        environment["npm_config_fetch_timeout"] = "120000"
        environment["npm_config_fetch_retries"] = "2"
        environment["DEBIAN_FRONTEND"] = "noninteractive"
        environment["TERM"] = "xterm-256color"
    }

    private suspend fun waitUntilReady() = withContext(Dispatchers.IO) {
        repeat(120) {
            if (serverProcess?.isAlive != true) serverFailure("OpenCode exited before its server became ready.")
            val connection = URL("http://127.0.0.1:$SERVER_PORT/api/session?limit=1").openConnection() as HttpURLConnection
            connection.connectTimeout = 1_000
            connection.readTimeout = 1_000
            try {
                if (connection.responseCode in 200..299) {
                    connection.inputStream.close()
                    return@withContext
                }
            } catch (_: Exception) {
                // The server can take a moment to bind while the first project is initialized.
            } finally {
                connection.disconnect()
            }
            Thread.sleep(500)
        }
        serverFailure("OpenCode did not start listening within one minute.")
    }

    private fun serverFailure(message: String): Nothing {
        val output = synchronized(serverOutput) { serverOutput.toString().takeLast(1_200).trim() }
        error(if (output.isBlank()) message else "$message\n$output")
    }

    private fun download(
        source: String,
        destination: File,
        sha256: String,
        expectedSize: Long,
        onProgress: (Long, Long) -> Unit,
    ) {
        val temporary = File(destination.parentFile, "${destination.name}.part")
        temporary.delete()
        val connection = URL(source).openConnection() as HttpURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "Runtime download failed with HTTP ${connection.responseCode}."
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        check(total <= expectedSize) { "Runtime download exceeded its expected size." }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                        if (total % 1_048_576 < buffer.size) onProgress(total, expectedSize)
                    }
                }
            }
            check(total == expectedSize) { "Runtime download was incomplete ($total of $expectedSize bytes)." }
            val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
            check(actualHash == sha256) { "Runtime download failed its SHA-256 integrity check." }
            destination.delete()
            check(temporary.renameTo(destination)) { "Could not save the verified runtime download." }
        } finally {
            connection.disconnect()
            temporary.delete()
        }
    }

    private fun extractRootfs(archive: File, destination: File) {
        val root = destination.toPath().toAbsolutePath().normalize()
        val directoryModes = mutableListOf<Pair<Path, Int>>()
        val hardlinks = mutableListOf<Pair<Path, String>>()
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(FileInputStream(archive)))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val relative = entry.name.removePrefix("./")
                if (relative.isEmpty() || relative == ".") continue
                require(!relative.startsWith("/")) { "The Debian archive contains an absolute path." }
                val target = root.resolve(relative).normalize()
                require(target.startsWith(root)) { "The Debian archive contains an unsafe path." }
                requireNoSymlinkParents(root, target)

                when {
                    entry.isDirectory -> {
                        Files.createDirectories(target)
                        directoryModes.add(target to entry.mode)
                    }
                    entry.isSymbolicLink -> {
                        Files.createDirectories(target.parent)
                        Files.createSymbolicLink(target, Path.of(entry.linkName))
                    }
                    entry.isLink -> hardlinks.add(target to entry.linkName)
                    entry.isFile -> {
                        Files.createDirectories(target.parent)
                        Files.newOutputStream(target).use { output -> tar.copyTo(output) }
                        setMode(target, entry.mode)
                    }
                }
            }
        }
        hardlinks.forEach { (target, linkName) ->
            val linked = root.resolve(linkName).normalize()
            require(linked.startsWith(root)) { "The Debian archive contains an unsafe hard link." }
            requireNoSymlinkParents(root, linked)
            Files.createDirectories(target.parent)
            Files.createLink(target, linked)
        }
        directoryModes.sortedByDescending { it.first.nameCount }.forEach { (path, mode) -> setMode(path, mode) }
    }

    private fun requireNoSymlinkParents(root: Path, target: Path) {
        var parent = target.parent
        while (parent != null && parent.startsWith(root)) {
            require(!Files.isSymbolicLink(parent)) { "The Debian archive contains a path through a symlink." }
            parent = parent.parent
        }
    }

    private fun setMode(path: Path, mode: Int) {
        val permissions = EnumSet.noneOf(PosixFilePermission::class.java)
        if (mode and 256 != 0) permissions.add(PosixFilePermission.OWNER_READ)
        if (mode and 128 != 0) permissions.add(PosixFilePermission.OWNER_WRITE)
        if (mode and 64 != 0) permissions.add(PosixFilePermission.OWNER_EXECUTE)
        if (mode and 32 != 0) permissions.add(PosixFilePermission.GROUP_READ)
        if (mode and 16 != 0) permissions.add(PosixFilePermission.GROUP_WRITE)
        if (mode and 8 != 0) permissions.add(PosixFilePermission.GROUP_EXECUTE)
        if (mode and 4 != 0) permissions.add(PosixFilePermission.OTHERS_READ)
        if (mode and 2 != 0) permissions.add(PosixFilePermission.OTHERS_WRITE)
        if (mode and 1 != 0) permissions.add(PosixFilePermission.OTHERS_EXECUTE)
        Files.setPosixFilePermissions(path, permissions)
    }

    private fun markerFor(rootfs: File) = File(rootfs, ".opencode-rootfs")

    private fun rootfsMetadata(abi: String): Download =
        if (abi == "arm64-v8a") {
            Download(
                "https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/657d5664bd8e7d6833fa48225b8110774cc17666/bookworm/slim/oci/blobs/rootfs.tar.gz",
                "7f1aa0b5c351d0542b2066749ed47608e5873bcdd1fd14f4df6f0a05cac02f8e",
                28_144_305,
            )
        } else {
            Download(
                "https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/865e49bb5782df1fa4b4c4d8d474e3583b67bfda/bookworm/slim/oci/blobs/rootfs.tar.gz",
                "b1dd3d113aab1041fd80cc61d9db7ffbc058f756bf46fc149a0d9aa8b85935f4",
                28_247_960,
            )
        }

    private fun bunMetadata(): Download {
        val abi = Build.SUPPORTED_ABIS.first { it == "arm64-v8a" || it == "x86_64" }
        return if (abi == "arm64-v8a") {
            Download(
                "https://github.com/oven-sh/bun/releases/download/bun-v$BUN_VERSION/bun-linux-aarch64.zip",
                "18656a3bf0ea5641f5796ae4213b75255579a70a0fded2f337933785568cdf84",
                51_133_631,
            )
        } else {
            Download(
                "https://github.com/oven-sh/bun/releases/download/bun-v$BUN_VERSION/bun-linux-x64.zip",
                "94559b3b528995a49452f9f2404cec74f2efd7d06e0a000a8cd214b02c3666eb",
                51_336_055,
            )
        }
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("OpenCode")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .build()

    private fun startForegroundCompat(notification: Notification) {
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Local server", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private data class Download(val url: String, val sha256: String, val size: Long)

    override fun onDestroy() {
        activeProcess?.destroyForcibly()
        serverProcess?.destroyForcibly()
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "ai.opencode.android.action.START_SERVER"
        const val ACTION_STOP = "ai.opencode.android.action.STOP_SERVER"
        private const val CHANNEL_ID = "opencode-local-server"
        private const val NOTIFICATION_ID = 4096
        private const val SERVER_PORT = 4096
        private const val BUN_VERSION = "1.4.5"
    }
}
