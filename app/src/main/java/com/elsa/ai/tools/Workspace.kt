package com.elsa.ai.tools

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.elsa.ai.data.Prefs

/** File access limited to the one folder the user picked (Storage Access Framework). */
class Workspace(private val context: Context, private val prefs: Prefs) {
    private val resolver get() = context.contentResolver

    private fun tree(): Uri = prefs.str("workspace").ifEmpty { error("No workspace folder. Choose one in Settings.") }.let(Uri::parse)
    private fun root(): Uri = DocumentsContract.buildDocumentUriUsingTree(tree(), DocumentsContract.getTreeDocumentId(tree()))

    private data class Entry(val uri: Uri, val name: String, val dir: Boolean)

    private fun children(parent: Uri): List<Entry> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(tree(), DocumentsContract.getDocumentId(parent))
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        val out = mutableListOf<Entry>()
        resolver.query(query, cols, null, null, null)?.use {
            while (it.moveToNext()) out += Entry(DocumentsContract.buildDocumentUriUsingTree(tree(), it.getString(0)),
                it.getString(1), it.getString(2) == Document.MIME_TYPE_DIR)
        }
        return out
    }

    private fun parts(path: String) = path.split('/').filter { it.isNotBlank() && it != "." }
        .also { require(".." !in it) { "'..' is not allowed" } }

    private fun find(path: String): Uri? {
        var current = root()
        for (name in parts(path)) current = children(current).firstOrNull { it.name == name }?.uri ?: return null
        return current
    }

    fun list(path: String): String {
        val dir = find(path) ?: error("Folder not found")
        return children(dir).joinToString("\n") { it.name + if (it.dir) "/" else "" }.ifEmpty { "(empty)" }
    }

    fun exists(path: String) = find(path) != null

    fun read(path: String): String {
        val uri = find(path) ?: error("File not found")
        return resolver.openInputStream(uri)!!.bufferedReader().use { r ->
            val buf = CharArray(60_000)
            var n = 0
            while (n < buf.size) { val got = r.read(buf, n, buf.size - n); if (got < 0) break; n += got }
            String(buf, 0, n)
        }
    }

    fun write(path: String, content: String) {
        val names = parts(path)
        require(names.isNotEmpty()) { "Empty path" }
        var dir = root()
        for (name in names.dropLast(1)) {
            dir = children(dir).firstOrNull { it.dir && it.name == name }?.uri
                ?: DocumentsContract.createDocument(resolver, dir, Document.MIME_TYPE_DIR, name) ?: error("Cannot create folder")
        }
        // octet-stream stops the provider from appending an extension to the file name.
        val file = children(dir).firstOrNull { !it.dir && it.name == names.last() }?.uri
            ?: DocumentsContract.createDocument(resolver, dir, "application/octet-stream", names.last()) ?: error("Cannot create file")
        resolver.openOutputStream(file, "wt")!!.use { it.write(content.toByteArray()) }
    }

    /** Every project file with its bytes, for a build. Build output and key files are left out. */
    fun projectFiles(): List<Pair<String, ByteArray>> {
        val out = mutableListOf<Pair<String, ByteArray>>()
        var total = 0L
        fun walk(dir: Uri, prefix: String) {
            for (e in children(dir)) {
                if (e.dir) {
                    if (e.name !in listOf("build", ".gradle", ".git", ".idea", "node_modules")) walk(e.uri, "$prefix${e.name}/")
                    continue
                }
                if (e.name.startsWith(".env") || e.name == "local.properties" || e.name.endsWith(".jks") ||
                    e.name.endsWith(".keystore") || e.name.endsWith(".zip") || e.name.endsWith(".apk")) continue
                val bytes = resolver.openInputStream(e.uri)!!.use { it.readBytes() }
                total += bytes.size
                require(out.size < 300 && total <= 5_000_000) { "Project is too large. Choose the project folder as the workspace." }
                out += "$prefix${e.name}" to bytes
            }
        }
        walk(root(), "")
        return out
    }

    fun delete(path: String) {
        require(parts(path).isNotEmpty()) { "Refusing to delete the whole workspace" }
        val uri = find(path) ?: error("Not found")
        check(DocumentsContract.deleteDocument(resolver, uri)) { "Delete failed" }
    }
}
