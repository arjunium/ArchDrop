package app.archdrop.android

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.OutputStream

class Downloads(private val resolver: ContentResolver, private val tree: Uri?) : Destination {
    override fun create(name: String): PendingFile {
        require(safeName(name))
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        // Both insertion APIs allocate a new document, including when a name already exists.
        val uri = if (Build.VERSION.SDK_INT >= 29 && tree == null) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/ArchDrop")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } else {
            val folder = requireNotNull(tree)
            val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            DocumentsContract.createDocument(resolver, parent, mime, name)
        } ?: error("Cannot create download")

        return object : PendingFile {
            private var published = false
            override fun open(): OutputStream = checkNotNull(resolver.openOutputStream(uri))
            override fun publish() {
                if (Build.VERSION.SDK_INT >= 29 && tree == null) {
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                    check(resolver.update(uri, values, null, null) == 1)
                }
                published = true
            }
            override fun close() {
                if (published) return
                if (Build.VERSION.SDK_INT >= 29 && tree == null) resolver.delete(uri, null, null)
                else DocumentsContract.deleteDocument(resolver, uri)
            }
        }
    }
}
