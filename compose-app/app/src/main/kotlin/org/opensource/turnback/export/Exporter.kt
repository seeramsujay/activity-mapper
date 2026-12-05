package org.opensource.turnback.export

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.opensource.turnback.data.Session
import org.opensource.turnback.data.TrackPoint
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes export files to cache/exports (the only folder the FileProvider exposes) and hands
 * them to the share sheet or to Downloads/TurnBack.
 *
 * Every export gets its own sub-folder, so two quick taps never write and read the same file;
 * folders older than a day are removed on the next export.
 */
class Exporter(private val context: Context) {

    private val root get() = File(context.cacheDir, "exports").apply { mkdirs() }

    private fun newExportDir(): File {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        root.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.deleteRecursively() }
        return File(root, UUID.randomUUID().toString()).apply { mkdirs() }
    }

    fun activityName(session: Session): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(session.startTime))
        return "${session.activityType.label} $date"
    }

    private fun baseName(session: Session): String =
        "turnback_${session.id}_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(session.startTime))

    suspend fun writeFormat(session: Session, points: List<TrackPoint>, format: TrackFormats.Format): File = withContext(Dispatchers.IO) {
        val content = TrackFormats.build(format, points, activityName(session), session.activityType, session.id, session.activeElapsedMs)
        File(newExportDir(), "${baseName(session)}.${format.extension}").apply { writeText(content) }
    }

    /** One .zip with every format. */
    suspend fun writeZip(session: Session, points: List<TrackPoint>): File = withContext(Dispatchers.IO) {
        val name = activityName(session)
        val file = File(newExportDir(), "${baseName(session)}.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for (format in TrackFormats.Format.entries) {
                zip.putNextEntry(ZipEntry("${baseName(session)}.${format.extension}"))
                zip.write(TrackFormats.build(format, points, name, session.activityType, session.id, session.activeElapsedMs).toByteArray())
                zip.closeEntry()
            }
        }
        file
    }

    /** Opens the system share sheet for [file]. */
    fun share(file: File, mimeType: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Copies [file] to Downloads/TurnBack through MediaStore (Android 10+, no storage permission).
     * Returns a user-facing location, or null on older Android versions (use [share] there).
     * The entry stays pending (hidden) until the copy completes and is removed if it fails,
     * so Downloads never shows an empty or partial file. Throws on I/O failure.
     */
    suspend fun saveToDownloads(file: File, mimeType: String): String? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TurnBack")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Downloads is not available")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Could not open the Downloads entry")
            out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        "Downloads/TurnBack/${file.name}"
    }
}
