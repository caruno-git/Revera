package com.music.spotui.data.offline

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException
import java.net.URLDecoder

/**
 * Storage Access Framework (SAF) helpers for saving, reading, and deleting music downloads
 * inside a user-picked folder (internal storage, SD card, or USB storage) without requiring
 * broad All Files Access.
 */
object SafDownloadDir {
    private const val COPY_BUFFER_BYTES = 256 * 1024
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val DOWNLOADS_AUTHORITY = "com.android.providers.downloads.documents"

    /**
     * Converts a SAF tree URI string into a readable folder label for Settings, e.g.:
     * - `content://com.android.externalstorage.documents/tree/primary%3AMusic%2FRevera`
     *   -> `Internal storage / Music/Revera`
     * - `content://com.android.externalstorage.documents/tree/1A2B-3C4D%3AMusic`
     *   -> `SD card (1A2B-3C4D) / Music`
     */
    fun formatTreeLabel(treeUriString: String): String {
        val trimmed = treeUriString.trim()
        if (trimmed.isBlank()) return ""
        val authority = extractAuthority(trimmed)
        val docId = extractTreeDocId(trimmed)
        if (docId.isNullOrBlank()) {
            return decodeSegment(trimmed.substringAfterLast('/')).ifBlank { trimmed }
        }
        return when (authority) {
            EXTERNAL_STORAGE_AUTHORITY -> formatExternalDocId(docId)
            DOWNLOADS_AUTHORITY -> formatDownloadsDocId(docId)
            else -> formatGenericDocId(docId)
        }
    }

    /** Returns the `.lrc` sidecar file name matching [audioFileName]. */
    fun lrcSidecarName(audioFileName: String): String {
        val base = audioFileName.substringBeforeLast('.', audioFileName)
        return "$base.lrc"
    }

    /** Resolves an external-storage SAF tree URI to a direct filesystem [File] when possible. */
    fun treeToFile(treeUri: Uri): File? {
        if (treeUri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return null
        val colon = docId.indexOf(':')
        if (colon < 0) return null
        val volume = docId.substring(0, colon)
        val rel = docId.substring(colon + 1).trim('/')
        val root = when {
            volume.equals("primary", ignoreCase = true) -> android.os.Environment.getExternalStorageDirectory()
            volume.matches(Regex("[A-Za-z0-9-]+")) -> File("/storage", volume)
            else -> return null
        }.canonicalFile
        val dir = if (rel.isEmpty()) root else File(root, rel).canonicalFile
        return dir.takeIf { it.path == root.path || it.path.startsWith(root.path + "/") }
    }

    internal fun extractAuthority(uriString: String): String {
        val afterScheme = uriString.substringAfter("://", "")
        if (afterScheme.isEmpty()) return ""
        return afterScheme.substringBefore('/')
    }

    internal fun extractTreeDocId(uriString: String): String? {
        val marker = "/tree/"
        val idx = uriString.indexOf(marker)
        if (idx < 0) return null
        val raw = uriString.substring(idx + marker.length)
            .substringBefore("/document/")
            .substringBefore('?')
            .substringBefore('#')
        if (raw.isBlank()) return null
        return decodeSegment(raw)
    }

    private fun decodeSegment(segment: String): String =
        runCatching { URLDecoder.decode(segment, Charsets.UTF_8.name()) }.getOrDefault(segment)

    private fun formatExternalDocId(docId: String): String {
        val colon = docId.indexOf(':')
        if (colon < 0) return docId
        val volume = docId.substring(0, colon)
        val rel = docId.substring(colon + 1).trim('/')
        val rootLabel = when {
            volume.equals("primary", ignoreCase = true) -> "Internal storage"
            volume.equals("home", ignoreCase = true) -> "Documents"
            else -> "SD card ($volume)"
        }
        return if (rel.isEmpty()) rootLabel else "$rootLabel / $rel"
    }

    private fun formatDownloadsDocId(docId: String): String {
        if (docId.startsWith("raw:")) {
            val path = docId.removePrefix("raw:").trimStart('/')
            val stripped = path.removePrefix("storage/emulated/0/")
            return if (stripped != path) "Internal storage / $stripped" else "/$path"
        }
        if (docId.equals("downloads", ignoreCase = true)) return "Downloads"
        return formatGenericDocId(docId)
    }

    private fun formatGenericDocId(docId: String): String {
        val colon = docId.indexOf(':')
        if (colon < 0) return docId
        val left = docId.substring(0, colon).trim('/')
        val right = docId.substring(colon + 1).trim('/')
        return when {
            left.isEmpty() -> right.ifEmpty { docId }
            right.isEmpty() -> left
            else -> "$left / $right"
        }
    }

    /** Persists read+write permission on a newly picked SAF tree URI. */
    fun takePersistablePermission(context: Context, treeUri: Uri): Boolean = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(treeUri, flags)
        true
    }.getOrDefault(false)

    /** Releases persisted read+write permission on [treeUri] when no longer referenced. */
    fun releasePersistablePermission(context: Context, treeUri: Uri) {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.releasePersistableUriPermission(treeUri, flags)
        }
    }

    /** True when the app holds persisted read+write permission AND the folder is currently mounted/reachable. */
    fun hasWriteAccess(context: Context, treeUri: Uri): Boolean {
        val resolver = context.contentResolver
        val persisted = resolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission && it.isWritePermission
        }
        if (!persisted) return false
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            resolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_FLAGS),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val flagsCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_FLAGS)
                if (flagsCol < 0) return@use true
                val flags = cursor.getInt(flagsCol)
                (flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE) != 0 || flags == 0
            } ?: false
        }.getOrDefault(false)
    }

    /** True when the app has persisted read permission and the SAF tree root can be queried. */
    fun hasReadAccess(context: Context, treeUri: Uri): Boolean {
        val resolver = context.contentResolver
        val persisted = resolver.persistedUriPermissions.any {
            it.uri == treeUri && it.isReadPermission
        }
        if (!persisted) return false
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            resolver.query(
                docUri,
                arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                null,
                null,
                null,
            )?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    /** True when [documentUri] still exists and can be queried via ContentResolver. */
    fun exists(context: Context, documentUri: Uri): Boolean = runCatching {
        context.contentResolver.query(
            documentUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
            null,
            null,
            null,
        )?.use { it.moveToFirst() } ?: false
    }.getOrDefault(false)

    /**
     * Writes [source] into [treeUri] under [displayName] (replacing any previous child with the
     * exact same name). Verifies byte count and removes partial documents on error.
     */
    fun writeFile(
        context: Context,
        treeUri: Uri,
        displayName: String,
        mimeType: String,
        source: File,
    ): Uri {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        findChild(context, treeUri, displayName)?.let { existing ->
            runCatching { DocumentsContract.deleteDocument(resolver, existing) }
        }
        val created = DocumentsContract.createDocument(resolver, parentUri, mimeType, displayName)
            ?: throw IOException("could not create document $displayName in selected folder")
        val expected = source.length()
        var written = 0L
        try {
            val output = resolver.openOutputStream(created, "wt")
                ?: throw IOException("could not open output stream for $displayName")
            output.use { out ->
                source.inputStream().use { input ->
                    val buf = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                    }
                    out.flush()
                }
            }
            if (written != expected) {
                throw IOException("incomplete write to selected folder ($written of $expected bytes)")
            }
            return created
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw if (e is IOException) e else IOException(e.message ?: "SAF write failed", e)
        }
    }

    /** Writes UTF-8 [text] (e.g. a `.lrc` sidecar) into [treeUri] under [displayName]. */
    fun writeText(
        context: Context,
        treeUri: Uri,
        displayName: String,
        mimeType: String,
        text: String,
    ): Uri? = runCatching {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        findChild(context, treeUri, displayName)?.let { existing ->
            runCatching { DocumentsContract.deleteDocument(resolver, existing) }
        }
        val created = DocumentsContract.createDocument(resolver, parentUri, mimeType, displayName) ?: return@runCatching null
        try {
            val output = resolver.openOutputStream(created, "wt")
                ?: throw IOException("could not open output stream for $displayName")
            output.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            created
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
    }.getOrNull()

    /** Deletes [documentUri] and, for FLAC files, any sibling `.lrc` sidecar in [sidecarTreeUri]. */
    fun deleteDocument(
        context: Context,
        documentUri: Uri,
        sidecarTreeUri: Uri? = null,
        audioFileName: String? = null,
    ): Boolean {
        val deleted = runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, documentUri)
        }.getOrDefault(false)
        if (sidecarTreeUri != null && !audioFileName.isNullOrBlank()) {
            findChild(context, sidecarTreeUri, lrcSidecarName(audioFileName))?.let { sidecar ->
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, sidecar) }
            }
        }
        return deleted
    }

    /** Metadata for an audio file discovered while scanning a SAF tree URI. */
    data class AudioDocument(
        val uri: Uri,
        val displayName: String,
        val relativeFolder: String,
        val sizeBytes: Long,
        val lastModifiedMs: Long,
        val treeUri: Uri,
        val parentDocId: String,
        val lrcUri: Uri? = null,
    )

    /** Reads a UTF-8 text document (such as a `.lrc` sidecar) from a SAF URI. */
    fun readText(context: Context, documentUri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(documentUri)?.use { input ->
            input.bufferedReader(Charsets.UTF_8).readText()
        }
    }.getOrNull()

    /** Finds a sibling `<basename>.lrc` document in [parentDocId] under [treeUri]. */
    fun findSiblingLrc(context: Context, treeUri: Uri, parentDocId: String, audioFileName: String): Uri? =
        findChild(context, treeUri, lrcSidecarName(audioFileName), parentDocId)

    /** Writes UTF-8 [text] as `<basename>.lrc` in [parentDocId] under [treeUri]. */
    fun writeSiblingLrc(
        context: Context,
        treeUri: Uri,
        parentDocId: String,
        audioFileName: String,
        text: String,
    ): Uri? = runCatching {
        val resolver = context.contentResolver
        val displayName = lrcSidecarName(audioFileName)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        findChild(context, treeUri, displayName, parentDocId)?.let { existing ->
            runCatching { DocumentsContract.deleteDocument(resolver, existing) }
        }
        val created = DocumentsContract.createDocument(resolver, parentUri, "text/plain", displayName) ?: return@runCatching null
        try {
            val output = resolver.openOutputStream(created, "wt")
                ?: throw IOException("could not open output stream for $displayName")
            output.use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            created
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            throw e
        }
    }.getOrNull()

    /**
     * Recursively lists audio documents under [treeUri], attaching any sibling `.lrc` sidecar URI
     * found in the same folder. Cycle-safe via visited document IDs.
     */
    fun listAudioDocuments(
        context: Context,
        treeUri: Uri,
        audioExtensions: Set<String>,
    ): List<AudioDocument> {
        val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return emptyList()
        val resolver = context.contentResolver
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val results = ArrayList<AudioDocument>()
        val visited = HashSet<String>()
        val queue = ArrayDeque<Pair<String, String>>()
        queue.add(rootDocId to "")

        while (queue.isNotEmpty()) {
            val (folderDocId, relativeFolder) = queue.removeFirst()
            if (!visited.add(folderDocId)) continue
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, folderDocId)
            val lrcByBaseName = HashMap<String, Uri>()
            val pendingAudio = ArrayList<AudioDocument>()

            runCatching {
                resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                    val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                    val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    val mimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                    val sizeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                    val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (idIdx < 0 || nameIdx < 0) return@use
                    while (cursor.moveToNext()) {
                        val docId = cursor.getString(idIdx) ?: continue
                        val name = cursor.getString(nameIdx) ?: continue
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            val childRel = if (relativeFolder.isEmpty()) name else "$relativeFolder/$name"
                            queue.add(docId to childRel)
                            continue
                        }
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext == "lrc") {
                            val base = name.substringBeforeLast('.', name).lowercase()
                            lrcByBaseName[base] = docUri
                        } else if (ext in audioExtensions || mime.startsWith("audio/")) {
                            val size = if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) cursor.getLong(sizeIdx) else 0L
                            val mod = if (modIdx >= 0 && !cursor.isNull(modIdx)) cursor.getLong(modIdx) else 0L
                            pendingAudio.add(
                                AudioDocument(
                                    uri = docUri,
                                    displayName = name,
                                    relativeFolder = relativeFolder,
                                    sizeBytes = size,
                                    lastModifiedMs = mod,
                                    treeUri = treeUri,
                                    parentDocId = folderDocId,
                                )
                            )
                        }
                    }
                }
            }
            for (audio in pendingAudio) {
                val base = audio.displayName.substringBeforeLast('.', audio.displayName).lowercase()
                results.add(audio.copy(lrcUri = lrcByBaseName[base]))
            }
        }
        return results
    }

    internal fun findChild(
        context: Context,
        treeUri: Uri,
        displayName: String,
        parentDocId: String? = null,
    ): Uri? = runCatching {
        val docId = parentDocId ?: DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (idIdx < 0 || nameIdx < 0) return@use null
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIdx) == displayName) {
                    return@use DocumentsContract.buildDocumentUriUsingTree(treeUri, cursor.getString(idIdx))
                }
            }
            null
        }
    }.getOrNull()
}
