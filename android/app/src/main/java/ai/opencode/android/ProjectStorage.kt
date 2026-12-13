package ai.opencode.android

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

internal object ProjectStorage {
    private val ignoredDirectories = setOf("node_modules", ".gradle", ".idea", "build", "dist", ".next")

    fun workspace(context: Context): File {
        val destination = File(context.filesDir, "workspace")
        val backup = File(context.filesDir, "workspace-previous")
        if (!destination.exists() && backup.exists()) {
            check(backup.renameTo(destination)) { "Could not restore the previous project workspace." }
        } else if (destination.exists() && backup.exists()) {
            check(backup.deleteRecursively()) { "Could not clean up the previous project workspace." }
        }
        check(destination.mkdirs() || destination.isDirectory) { "Could not create the app's project workspace." }
        return destination
    }

    fun import(context: Context, treeUri: Uri) {
        val source = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("The selected project folder is unavailable.")
        require(source.isDirectory) { "Select a project folder." }

        val destination = workspace(context)
        val temporary = File(context.filesDir, "workspace-import")
        val backup = File(context.filesDir, "workspace-previous")
        temporary.deleteRecursively()
        check(temporary.mkdirs()) { "Could not prepare the new project workspace." }
        try {
            source.listFiles().forEach { copyFromDocument(context, it, temporary) }
            if (backup.exists()) {
                check(backup.deleteRecursively()) { "Could not clean up the previous project workspace." }
            }
            check(destination.renameTo(backup)) { "Could not preserve the current project workspace." }
            if (!temporary.renameTo(destination)) {
                check(backup.renameTo(destination)) { "Could not restore the previous project workspace." }
                error("Could not install the imported project workspace.")
            }
            backup.deleteRecursively()
        } catch (failure: Exception) {
            temporary.deleteRecursively()
            throw failure
        }
    }

    fun export(context: Context, treeUri: Uri) {
        val destination = DocumentFile.fromTreeUri(context, treeUri)
            ?: error("The selected project folder is unavailable.")
        require(destination.isDirectory) { "The selected project folder is unavailable." }
        workspace(context).listFiles()?.forEach { copyToDocument(context, it, destination) }
    }

    private fun copyFromDocument(context: Context, source: DocumentFile, parent: File) {
        val name = requireNotNull(source.name) { "The selected project contains an item without a name." }
        require(name != "." && name != ".." && '/' !in name && '\\' !in name) {
            "The selected project folder contains an invalid file name."
        }
        if (source.isDirectory) {
            if (name in ignoredDirectories) return
            val directory = File(parent, name)
            check(directory.mkdirs() || directory.isDirectory) { "Could not create project directory $name." }
            source.listFiles().forEach { copyFromDocument(context, it, directory) }
            return
        }

        if (!source.isFile) return
        context.contentResolver.openInputStream(source.uri)?.use { input ->
            File(parent, name).outputStream().use { output -> input.copyTo(output) }
        } ?: error("Could not read $name from the selected project folder.")
    }

    private fun copyToDocument(context: Context, source: File, parent: DocumentFile) {
        val existing = parent.findFile(source.name)
        if (source.isDirectory) {
            if (source.name in ignoredDirectories) return
            val directory = existing?.takeIf { it.isDirectory } ?: run {
                if (existing != null) {
                    check(existing.delete()) { "Could not replace ${source.name} in the selected folder." }
                }
                parent.createDirectory(source.name)
                    ?: error("Could not create ${source.name} in the selected folder.")
            }
            source.listFiles()?.forEach { copyToDocument(context, it, directory) }
            return
        }

        if (existing != null) {
            check(existing.delete()) { "Could not replace ${source.name} in the selected folder." }
        }
        val target = parent.createFile("application/octet-stream", source.name)
            ?: error("Could not create ${source.name} in the selected folder.")
        context.contentResolver.openOutputStream(target.uri, "wt")?.use { output ->
            source.inputStream().use { input -> input.copyTo(output) }
        } ?: error("Could not write ${source.name} to the selected folder.")
    }
}
