package app.manubrium.android.data

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

/** Stops a download for good, with a reason to show. */
internal class Stop(message: String) : IOException(message)

/** Where one download's files are kept. */
internal interface DownloadFolder {
    /** Null if there is no such file. */
    fun size(name: String): Long?
    fun open(name: String, append: Boolean): OutputStream

    /** Cuts the end off a file that is longer than [size]. */
    fun truncate(name: String, size: Long)

    /** Returns the new address. */
    fun rename(from: String, to: String): String
    fun uri(name: String): String

    /** Room left on the disk that holds [name]. */
    fun free(name: String): Long
    fun delete(name: String)

    /** Removes the download's own folder and its show's, if nothing is left in them. */
    fun tidy()
}

private val ILLEGAL = Regex("[<>:\"/\\\\|?*\\x00-\\x1f]")
private val RESERVED = Regex("^(con|prn|aux|nul|com\\d|lpt\\d)(\\.|$)", RegexOption.IGNORE_CASE)

/** A name that is safe as a file or folder, also on a card that is later read by a computer. */
internal fun safeName(text: String?): String {
    val clean = text.orEmpty().replace(ILLEGAL, " ").replace(Regex("\\s+"), " ").trim().take(100).trimEnd('.', ' ')
    return if (clean.isEmpty() || RESERVED.containsMatchIn(clean)) "_$clean" else clean
}

/** The app's own storage. */
internal class PlainFolder(private val root: File, private val path: List<String>) : DownloadFolder {
    private val dir = path.fold(root) { at, name -> File(at, name) }

    override fun size(name: String): Long? = File(dir, name).takeIf { it.isFile }?.length()
    override fun open(name: String, append: Boolean): OutputStream {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw Stop("The download folder can't be written to.")
        return FileOutputStream(File(dir, name), append)
    }

    override fun truncate(name: String, size: Long) = FileOutputStream(File(dir, name), true).use<FileOutputStream, Unit> { it.channel.truncate(size) }

    override fun rename(from: String, to: String): String {
        if (!File(dir, from).renameTo(File(dir, to))) throw Stop("Could not finish the file.")
        return uri(to)
    }

    override fun uri(name: String): String = "file://" + File(dir, name).toURI().rawPath
    override fun free(name: String): Long = dir.usableSpace
    override fun delete(name: String) {
        File(dir, name).delete()
    }

    override fun tidy() {
        var at: File = dir
        repeat(path.size) {
            if (!at.delete()) return // a folder with something in it can't be deleted
            at = at.parentFile ?: return
        }
    }
}

/** A folder the user picked in the system's file chooser. */
internal class PickedFolder(context: Context, private val tree: Uri, private val path: List<String>) : DownloadFolder {
    private val resolver = context.contentResolver
    private val files = HashMap<String, Uri>()
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private var dir: Uri? = null

    private fun <T> reach(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e as? Stop ?: Stop(LOST)
    } catch (_: RuntimeException) { // the permission or the folder is gone, or its app misbehaves
        throw Stop(LOST)
    }

    private fun children(parent: Uri): Map<String, Uri> = buildMap {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        resolver.query(list, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            while (it.moveToNext()) put(it.getString(1) ?: continue, DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
        }
    }

    private fun create(parent: Uri, type: String, name: String): Uri =
        DocumentsContract.createDocument(resolver, parent, type, name) ?: throw Stop(LOST)

    private fun folder(create: Boolean): Uri? {
        dir?.let { return it }
        var at = root
        for (name in path) at = children(at)[name] ?: if (create) create(at, Document.MIME_TYPE_DIR, name) else return null
        dir = at
        return at
    }

    private fun find(name: String): Uri? = files[name] ?: folder(false)?.let { children(it)[name] }?.also { files[name] = it }

    override fun size(name: String): Long? = reach {
        val file = find(name) ?: return@reach null
        resolver.openFileDescriptor(file, "r")?.use { it.statSize.coerceAtLeast(0) }
    }

    override fun open(name: String, append: Boolean): OutputStream = reach {
        // a plain type, or the file's app may add an ending of its own
        val file = find(name) ?: create(folder(true)!!, "application/octet-stream", name).also { files[name] = it }
        val descriptor = resolver.openFileDescriptor(file, if (append) "rw" else "rwt") ?: throw Stop(LOST)
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).apply { if (append) channel.position(channel.size()) }
    }

    override fun truncate(name: String, size: Long) = reach {
        val descriptor = resolver.openFileDescriptor(find(name) ?: throw Stop(LOST), "rw") ?: throw Stop(LOST)
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use<FileOutputStream, Unit> { it.channel.truncate(size) }
    }

    override fun rename(from: String, to: String): String = reach {
        val file = find(from) ?: throw Stop(LOST)
        // some places can't rename; the file plays just as well under its first name
        val new = runCatching { DocumentsContract.renameDocument(resolver, file, to) }.getOrNull() ?: file
        files.remove(from)
        files[to] = new
        new.toString()
    }

    override fun uri(name: String): String = reach { find(name)?.toString() ?: throw Stop(LOST) }
    override fun free(name: String): Long = runCatching {
        resolver.openFileDescriptor(find(name)!!, "r")!!.use { d -> Os.fstatvfs(d.fileDescriptor).let { it.f_bavail * it.f_frsize } }
    }.getOrDefault(Long.MAX_VALUE) // unknown, as in a cloud folder

    override fun delete(name: String) {
        runCatching { find(name)?.let { DocumentsContract.deleteDocument(resolver, it) } }
        files.remove(name)
    }

    override fun tidy() {
        runCatching {
            // deleting a folder here takes its contents along, so look first
            for (depth in path.size downTo 1) {
                var at = root
                for (name in path.take(depth)) at = children(at)[name] ?: return
                if (children(at).isNotEmpty()) return
                DocumentsContract.deleteDocument(resolver, at)
            }
        }
    }

    private companion object {
        const val LOST = "The download folder can't be reached. Choose it again in Settings."
    }
}
