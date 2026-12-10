package io.gitpush

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.FileOutputStream
import java.io.File
import java.io.IOException

class Source(val uri: Uri?, val isDir: Boolean, val name: String, val includeRoot: Boolean = true, val file: File? = null)

/** One row of the numbered preview. Folders end with "/" and own the rows [index+1, end). */
class Item(val path: String, val isDir: Boolean, val uri: Uri?, val size: Long, val depth: Int, val virtual: Boolean = false, val file: File? = null) {
    var end: Int = 0
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
    val dir: String get() = path.trimEnd('/').let { if (it.contains('/')) it.substringBeforeLast('/') + "/" else "" }
}

class ScanResult(val items: List<Item>, val notes: List<String>)

object Saf {
    private val HIDDEN_ROOT = listOf(".github", ".gitignore", ".gitattributes", ".gitkeep", ".gitmodules", ".gitlab-ci.yml", ".gitlab", ".vscode", ".editorconfig", ".dockerignore", ".env.example", ".npmrc", ".prettierrc", ".eslintrc.json", ".circleci", ".husky")
    private val HIDDEN_ANY = listOf(".gitignore", ".gitkeep", ".gitattributes")
    private const val DIR_MIME = DocumentsContract.Document.MIME_TYPE_DIR

    fun displayName(cr: ContentResolver, uri: Uri): String? = try {
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    fun fileSize(cr: ContentResolver, uri: Uri): Long = try {
        cr.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else 0L } ?: 0L
    } catch (e: Exception) {
        0L
    }

    /** Recursively scans all sources. Folder structure is kept: every item path is relative to the repository root. */
    fun scan(ctx: Context, sources: List<Source>, onProgress: (Int) -> Unit, cancelled: () -> Boolean): ScanResult {
        val cr = ctx.contentResolver
        val items = ArrayList<Item>()
        val notes = ArrayList<String>()
        val seen = HashSet<String>()
        for (src in sources) {
            if (cancelled()) break
            if (src.file != null) {
                scanFile(src, items, notes, seen, onProgress, cancelled)
                continue
            }
            val srcUri = src.uri ?: continue
            if (src.isDir && !src.includeRoot) {
                // only the contents: inner folders and files go to the repository root, the outer folder name is not used
                scanDir(cr, srcUri, DocumentsContract.getTreeDocumentId(srcUri), "", 0, items, seen, notes, onProgress, cancelled)
            } else if (src.isDir) {
                val rootId = DocumentsContract.getTreeDocumentId(srcUri)
                val rootName = src.name.ifBlank { "folder" }
                val rootPath = "$rootName/"
                if (!seen.add(rootPath)) {
                    notes.add("Duplicate source skipped: $rootPath")
                    continue
                }
                val idx = items.size
                items.add(Item(rootPath, true, DocumentsContract.buildDocumentUriUsingTree(srcUri, rootId), 0, 0))
                scanDir(cr, srcUri, rootId, rootPath, 1, items, seen, notes, onProgress, cancelled)
                if (items.size == idx + 1) addKeep(items, rootPath, 1, seen)
                items[idx].end = items.size
            } else {
                if (!seen.add(src.name)) {
                    notes.add("Duplicate path skipped: ${src.name}")
                    continue
                }
                items.add(Item(src.name, false, srcUri, fileSize(cr, srcUri), 0).also { it.end = items.size + 1 })
                onProgress(items.size)
            }
        }
        return ScanResult(items, notes)
    }

    private fun scanFile(src: Source, items: ArrayList<Item>, notes: ArrayList<String>, seen: HashSet<String>, onProgress: (Int) -> Unit, cancelled: () -> Boolean) {
        val f = src.file ?: return
        if (!src.isDir) {
            if (seen.add(src.name)) items.add(Item(src.name, false, null, f.length(), 0, file = f).also { it.end = items.size + 1 })
            else notes.add("Duplicate path skipped: ${src.name}")
            return
        }
        if (src.includeRoot) {
            val rootPath = f.name + "/"
            if (!seen.add(rootPath)) {
                notes.add("Duplicate source skipped: $rootPath")
                return
            }
            val idx = items.size
            items.add(Item(rootPath, true, null, 0, 0, file = f))
            walk(f, rootPath, 1, items, seen, notes, onProgress, cancelled)
            if (items.size == idx + 1) addKeep(items, rootPath, 1, seen)
            items[idx].end = items.size
        } else {
            walk(f, "", 0, items, seen, notes, onProgress, cancelled)
        }
    }

    private fun walk(dir: File, prefix: String, depth: Int, items: ArrayList<Item>, seen: HashSet<String>, notes: ArrayList<String>, onProgress: (Int) -> Unit, cancelled: () -> Boolean) {
        val kids = dir.listFiles()
        if (kids == null) {
            notes.add("Cannot read folder: ${prefix.ifEmpty { dir.name + "/" }}")
            return
        }
        kids.sortWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        for (k in kids) {
            if (cancelled()) return
            if (java.nio.file.Files.isSymbolicLink(k.toPath())) {
                notes.add("Skipped symlink: $prefix${k.name}")
                continue
            }
            if (k.isDirectory) {
                if (k.name == ".git") {
                    notes.add("Skipped nested Git metadata folder: $prefix.git/")
                    continue
                }
                val p = "$prefix${k.name}/"
                if (!seen.add(p)) continue
                val idx = items.size
                items.add(Item(p, true, null, 0, depth, file = k))
                walk(k, p, depth + 1, items, seen, notes, onProgress, cancelled)
                if (items.size == idx + 1) addKeep(items, p, depth + 1, seen)
                items[idx].end = items.size
            } else if (k.isFile) {
                val p = "$prefix${k.name}"
                if (!seen.add(p)) continue
                items.add(Item(p, false, null, k.length(), depth, file = k).also { it.end = items.size + 1 })
                if (items.size % 25 == 0) onProgress(items.size)
            }
        }
    }

    fun copyFile(src: File, dest: File, limit: Long, cancelled: () -> Boolean): Long {
        var total = 0L
        java.io.FileInputStream(src).use { i ->
            FileOutputStream(dest).use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    if (cancelled()) throw IOException("cancelled")
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    total += n
                    if (total > limit) throw IOException("too large")
                }
            }
        }
        return total
    }

    private fun addKeep(items: ArrayList<Item>, dirPath: String, depth: Int, seen: HashSet<String>) {
        val p = dirPath + ".gitkeep"
        if (seen.add(p)) items.add(Item(p, false, null, 0, depth, virtual = true).also { it.end = items.size + 1 })
    }

    private class Child(val id: String, val name: String, val mime: String, val size: Long, val flags: Int)

    private fun scanDir(
        cr: ContentResolver, tree: Uri, docId: String, prefix: String, depth: Int, items: ArrayList<Item>,
        seen: HashSet<String>, notes: ArrayList<String>, onProgress: (Int) -> Unit, cancelled: () -> Boolean
    ) {
        val kids = ArrayList<Child>()
        val q = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        try {
            cr.query(
                q,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_FLAGS
                ), null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    kids.add(Child(c.getString(0), c.getString(1) ?: continue, c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3), c.getInt(4)))
                }
            }
        } catch (e: Exception) {
            notes.add("Could not read $prefix (${e.message})")
            return
        }
        // Some document providers do not list hidden (dot) entries such as .github; probe the well-known ones directly.
        val have = kids.map { it.name }.toHashSet()
        val names = if (depth <= 1) HIDDEN_ROOT else HIDDEN_ANY
        for (hn in names) {
            if (hn in have) continue
            try {
                cr.query(
                    DocumentsContract.buildDocumentUriUsingTree(tree, "$docId/$hn"),
                    arrayOf(
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
                        DocumentsContract.Document.COLUMN_FLAGS
                    ), null, null, null
                )?.use { c ->
                    if (c.moveToFirst() && (c.getString(1) ?: "") == hn) {
                        kids.add(Child(c.getString(0), hn, c.getString(2) ?: "", if (c.isNull(3)) 0L else c.getLong(3), c.getInt(4)))
                        notes.add("Recovered hidden entry: $prefix$hn")
                    }
                }
            } catch (_: Exception) {
            }
        }
        kids.sortWith(compareBy<Child>({ it.mime != DIR_MIME }, { it.name.lowercase() }))
        for (k in kids) {
            if (cancelled()) return
            if (k.name == "." || k.name == ".." || k.name.contains('/')) continue
            if (k.mime == DIR_MIME) {
                if (k.name == ".git") {
                    notes.add("Skipped nested Git metadata folder: $prefix.git/")
                    continue
                }
                val p = "$prefix${k.name}/"
                if (!seen.add(p)) continue
                val idx = items.size
                items.add(Item(p, true, DocumentsContract.buildDocumentUriUsingTree(tree, k.id), 0, depth))
                scanDir(cr, tree, k.id, p, depth + 1, items, seen, notes, onProgress, cancelled)
                if (items.size == idx + 1) addKeep(items, p, depth + 1, seen)
                items[idx].end = items.size
            } else {
                if (k.flags and DocumentsContract.Document.FLAG_VIRTUAL_DOCUMENT != 0) {
                    notes.add("Skipped cloud/virtual document: $prefix${k.name}")
                    continue
                }
                val p = "$prefix${k.name}"
                if (!seen.add(p)) continue
                items.add(Item(p, false, DocumentsContract.buildDocumentUriUsingTree(tree, k.id), k.size, depth).also { it.end = items.size + 1 })
                if (items.size % 25 == 0) onProgress(items.size)
            }
        }
    }

    /** Copies a SAF document to [dest]. Returns bytes copied. Aborts with IOException("too large") above [limit]. */
    fun copy(ctx: Context, uri: Uri, dest: File, limit: Long, cancelled: () -> Boolean): Long {
        var total = 0L
        val ins = ctx.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open file")
        ins.use { i ->
            FileOutputStream(dest).use { o ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    if (cancelled()) throw IOException("cancelled")
                    val n = i.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    total += n
                    if (total > limit) throw IOException("too large")
                }
            }
        }
        return total
    }

    /**
     * Parses "A", "1", "1,3,4", "2-5" (1-based). A = ALL. Returns indices (0-based) or an error message.
     * "A" is never treated as a file name or Git command.
     */
    fun parseSelection(textIn: String, n: Int): Pair<List<Int>?, String?> {
        val t = textIn.trim()
        if (t.isEmpty()) return null to "Type A for ALL, or numbers like 1,3,4 or 2-5"
        val out = LinkedHashSet<Int>()
        for (tokRaw in t.split(Regex("[,;\\s]+"))) {
            val tok = tokRaw.trim()
            if (tok.isEmpty()) continue
            if (tok.equals("A", true) || tok.equals("ALL", true)) {
                for (i in 0 until n) out.add(i)
                continue
            }
            val m = Regex("^(\\d+)(?:-(\\d+))?$").matchEntire(tok) ?: return null to "Invalid entry: \"$tok\" (use A, 1, 1,3,4 or 2-5)"
            val a = m.groupValues[1].toInt()
            val b = if (m.groupValues[2].isEmpty()) a else m.groupValues[2].toInt()
            if (a < 1 || b > n || a > b) return null to "Out of range: \"$tok\" (1-$n)"
            for (i in a..b) out.add(i - 1)
        }
        return out.toList() to null
    }
}
