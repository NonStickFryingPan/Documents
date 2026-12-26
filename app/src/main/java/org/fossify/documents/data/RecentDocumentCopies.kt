package org.fossify.documents.data

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

internal class RecentDocumentCopies(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val copiesDir = File(appContext.filesDir, COPIES_DIRECTORY_NAME)
    private val authority = "${appContext.packageName}.fileprovider"

    fun isManagedCopy(uri: Uri): Boolean {
        if (uri.scheme != "file") {
            return false
        }
        val path = uri.path.orEmpty()
        if (path.isBlank()) {
            return false
        }
        return runCatching {
            val rootPath = copiesDir.canonicalPath + File.separator
            File(path).canonicalPath.startsWith(rootPath)
        }.getOrDefault(false)
    }

    fun existingCopyUri(sourceUri: Uri): Uri? {
        val copyDir = copyDirectory(sourceUri)
        if (!copyDir.isDirectory) {
            return null
        }
        val copyFile = copyDir.listFiles()
            ?.firstOrNull { it.isFile && !it.isTempCopy() }
            ?: return null
        return Uri.fromFile(copyFile)
    }

    fun saveCopy(sourceUri: Uri, displayName: String, mimeType: String): Uri? {
        if (sourceUri.scheme != "content" || isManagedCopy(sourceUri)) {
            return null
        }

        val copyDir = copyDirectory(sourceUri)
        if (!copyDir.exists() && !copyDir.mkdirs()) {
            return null
        }

        val safeName = sanitizeCopyFileName(displayName, mimeType)
        val targetFile = File(copyDir, safeName)
        if (!isInsideDirectory(targetFile, copyDir)) {
            return null
        }

        var tempFile: File? = null
        return try {
            tempFile = File.createTempFile(TEMP_FILE_PREFIX, TEMP_FILE_SUFFIX, copyDir)
            val saved = copyStreamToFile(sourceUri, tempFile) && replaceTargetFile(tempFile, targetFile)
            if (saved) {
                tempFile = null
                targetFile.setReadOnly()
                deleteReplacedCopies(copyDir, targetFile)
                Uri.fromFile(targetFile)
            } else {
                tempFile.delete()
                deleteDirIfEmpty(copyDir)
                null
            }
        } catch (_: IOException) {
            tempFile?.delete()
            deleteDirIfEmpty(copyDir)
            null
        } catch (_: SecurityException) {
            tempFile?.delete()
            deleteDirIfEmpty(copyDir)
            null
        }
    }

    fun deleteCopy(uri: Uri) {
        if (!isManagedCopy(uri)) {
            return
        }
        try {
            val file = File(uri.path.orEmpty()).canonicalFile
            val parent = file.parentFile
            file.delete()
            if (parent != null && parent.canonicalFile.parentFile == copiesDir.canonicalFile) {
                deleteDirIfEmpty(parent)
            }
        } catch (_: IOException) {
            // Ignore cleanup failure for an already missing or inaccessible copy.
        }
    }

    fun pruneOrphans(retainedUris: Set<String>) {
        if (!copiesDir.isDirectory) {
            return
        }
        val retainedPaths = retainedUris
            .mapNotNull { uriString ->
                val uri = uriString.toUri()
                if (isManagedCopy(uri)) {
                    runCatching { File(uri.path.orEmpty()).canonicalPath }.getOrNull()
                } else {
                    null
                }
            }
            .toSet()

        val staleCutoffMs = System.currentTimeMillis() - STALE_TEMP_FILE_AGE_MS
        copiesDir.listFiles()?.forEach { childDir ->
            if (!childDir.isDirectory) {
                childDir.delete()
                return@forEach
            }
            childDir.listFiles()?.forEach { file ->
                val isRecentTemp = file.isTempCopy() && file.lastModified() >= staleCutoffMs
                val canonicalPath = runCatching { file.canonicalPath }.getOrNull()
                if (!isRecentTemp && canonicalPath !in retainedPaths) {
                    file.delete()
                }
            }
            deleteDirIfEmpty(childDir)
        }
    }

    fun shareableUri(uri: Uri): Uri {
        if (!isManagedCopy(uri)) {
            return uri
        }
        return runCatching {
            FileProvider.getUriForFile(appContext, authority, File(uri.path.orEmpty()))
        }.getOrDefault(uri)
    }

    private fun copyStreamToFile(sourceUri: Uri, destination: File): Boolean {
        val input = appContext.contentResolver.openInputStream(sourceUri) ?: return false
        return input.use { source ->
            destination.outputStream().use { output ->
                copyWithLimit(source, output, MAX_COPY_BYTES)
            }
        }
    }

    private fun copyDirectory(sourceUri: Uri): File {
        return File(copiesDir, recentCopyKey(sourceUri.toString()))
    }

    companion object {
        const val COPIES_DIRECTORY_NAME = "recent_documents"
        private const val MAX_COPY_BYTES = 100L * 1024L * 1024L
        private const val STALE_TEMP_FILE_AGE_MS = 60_000L
    }
}

private fun copyWithLimit(
    source: InputStream,
    output: OutputStream,
    maxBytes: Long,
): Boolean {
    var totalBytes = 0L
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = source.read(buffer)
        if (count == -1) {
            return true
        }
        totalBytes += count
        if (totalBytes > maxBytes) {
            return false
        }
        output.write(buffer, 0, count)
    }
}

private fun replaceTargetFile(source: File, target: File): Boolean {
    if (source.renameTo(target)) {
        return true
    }
    if (target.exists() && !target.delete()) {
        return false
    }
    return source.renameTo(target)
}

private fun deleteReplacedCopies(copyDir: File, keepFile: File) {
    val keepPath = keepFile.canonicalPath
    copyDir.listFiles()
        ?.filter { it.isFile && !it.isTempCopy() && it.canonicalPath != keepPath }
        ?.forEach(File::delete)
}

private fun isInsideDirectory(file: File, directory: File): Boolean {
    return runCatching {
        file.canonicalFile.parentFile == directory.canonicalFile
    }.getOrDefault(false)
}

private fun deleteDirIfEmpty(dir: File) {
    if (dir.isDirectory && dir.listFiles().isNullOrEmpty()) {
        dir.delete()
    }
}

private fun File.isTempCopy(): Boolean {
    return name.startsWith(TEMP_FILE_PREFIX) && name.endsWith(TEMP_FILE_SUFFIX)
}

private const val TEMP_FILE_PREFIX = ".tmp-"
private const val TEMP_FILE_SUFFIX = ".part"

internal fun recentCopyKey(uriString: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(uriString.toByteArray(Charsets.UTF_8))
    return digest.take(KEY_BYTE_LENGTH).joinToString(separator = "") { byte ->
        "%02x".format(byte)
    }
}

internal fun sanitizeCopyFileName(
    displayName: String,
    mimeType: String,
    extensionResolver: (String) -> String? = { type ->
        MimeTypeMap.getSingleton().getExtensionFromMimeType(type)
    },
): String {
    val rawName = displayName
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace(UNSAFE_FILENAME_CHARS, "_")
        .trim()
        .trim('.')
    val baseOrFallback = rawName.ifBlank { DEFAULT_COPY_NAME }
    val normalizedMime = mimeType.substringBefore(';').trim().lowercase()
    val hasExtension = baseOrFallback.lastIndexOf('.') > 0
    val withExtension = if (!hasExtension && normalizedMime.isNotBlank()) {
        val extension = extensionResolver(normalizedMime)?.trim()?.trim('.')
        if (extension.isNullOrBlank()) baseOrFallback else "$baseOrFallback.$extension"
    } else {
        baseOrFallback
    }
    return truncateUtf8FileName(withExtension, MAX_FILENAME_BYTES)
}

private fun truncateUtf8FileName(fileName: String, maxBytes: Int): String {
    if (fileName.toByteArray(Charsets.UTF_8).size <= maxBytes) {
        return fileName
    }
    val dotIndex = fileName.lastIndexOf('.')
    val extension = if (dotIndex > 0) fileName.substring(dotIndex) else ""
    val stem = if (dotIndex > 0) fileName.substring(0, dotIndex) else fileName
    val extensionBytes = extension.toByteArray(Charsets.UTF_8).size
    val stemBudget = (maxBytes - extensionBytes).coerceAtLeast(1)
    val builder = StringBuilder()
    var usedBytes = 0
    for (ch in stem) {
        val charBytes = ch.toString().toByteArray(Charsets.UTF_8).size
        if (usedBytes + charBytes > stemBudget) {
            break
        }
        builder.append(ch)
        usedBytes += charBytes
    }
    return (builder.toString().trim().trim('.').ifBlank { DEFAULT_COPY_NAME }) + extension
}

private const val DEFAULT_COPY_NAME = "document"
private const val KEY_BYTE_LENGTH = 16
private const val MAX_FILENAME_BYTES = 180
private val UNSAFE_FILENAME_CHARS = Regex("[\\p{Cntrl}:*?\"<>|]")
