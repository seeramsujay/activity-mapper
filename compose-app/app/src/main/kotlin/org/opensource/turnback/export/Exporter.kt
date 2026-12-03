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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Writes export files to cache/exports (the only folder the FileProvider exposes) and hands
 * them to the share sheet or to Downloads/TurnBack.
 */
class Exporter(private val context: Context) {

    private val dir get() = File(context.cacheDir, "exports").apply { mkdirs() }

    fun activityName(session: Session): String {
        val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(session.startTime))
        return "${session.activityType.label} $date"
    }

    private fun baseName(session: Session): String =
        "turnback_${session.id}_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date(session.startTime))

    suspend fun writeFormat(session: Session, points: List<TrackPoint>, format: TrackFormats.Format): File = withContext(Dispatchers.IO) {
        val content = TrackFormats.build(format, points, activityName(session), session.activityType, session.id)
        File(dir, "${baseName(session)}.${format.extension}").apply { writeText(content) }
    }

    /** One .zip with every format. */
    suspend fun writeZip(session: Session, points: List<TrackPoint>): File = withContext(Dispatchers.IO) {
        val name = activityName(session)
        val file = File(dir, "${baseName(session)}.zip")
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for (format in TrackFormats.Format.entries) {
                zip.putNextEntry(ZipEntry("${baseName(session)}.${format.extension}"))
                zip.write(TrackFormats.build(format, points, name, session.activityType, session.id).toByteArray())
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
     */
    suspend fun saveToDownloads(file: File, mimeType: String): String? = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext null
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/TurnBack")
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
        resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: return@withContext null
        "Downloads/TurnBack/${file.name}"
    }
}
