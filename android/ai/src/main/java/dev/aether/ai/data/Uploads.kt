package dev.aether.ai.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The small part of an image that is safe to write to disk: a 96 px thumbnail
 * and the OCR text. The full-resolution copy lives in [Attachment] only, in
 * memory, so a chat history never balloons into tens of megabytes.
 */
data class AttachmentMeta(
    val name: String,
    val bytes: Int,
    val thumbnail: String,
    val ocr: String,
)

/** A picked image, held in memory until the message is sent. */
data class Attachment(
    val meta: AttachmentMeta,
    val base64: String,
    val mime: String,
    val width: Int,
    val height: Int,
)

class UploadTooLarge(val bytes: Long) : Exception(
    "That image is ${Uploads.describe(bytes)}. The limit is 10 MB.",
)

object Uploads {

    const val MAX_BYTES = 10L * 1024 * 1024

    /** Long edge sent to the provider. Above this, cost climbs and quality doesn't. */
    private const val MAX_EDGE = 1568
    private const val THUMB_EDGE = 96
    private const val JPEG_QUALITY = 85

    fun describe(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024 -> "${bytes / 1024} KB"
        else -> "$bytes B"
    }

    /**
     * Reads the image, enforces the cap on the bytes actually read (a content
     * provider can report no size, or the wrong one), downscales it, and runs
     * OCR. Throws [UploadTooLarge] or IllegalStateException with a message
     * meant for the user.
     */
    suspend fun prepare(context: Context, uri: Uri): Attachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver

        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            ?: "image"

        val declared = resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L }
            ?: -1L

        // Cheap rejection before pulling megabytes into memory.
        if (declared > MAX_BYTES) throw UploadTooLarge(declared)

        val raw = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("That file could not be read.")
        if (raw.size > MAX_BYTES) throw UploadTooLarge(raw.size.toLong())

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("That file is not an image.")
        }

        val bitmap = decodeScaled(raw, bounds.outWidth, bounds.outHeight)
            ?: throw IllegalStateException("That image could not be decoded.")

        val ocr = readText(bitmap)
        val full = bitmap.toJpeg(JPEG_QUALITY)
        val thumb = bitmap.scaledTo(THUMB_EDGE).toJpeg(60)
        val width = bitmap.width
        val height = bitmap.height
        bitmap.recycle()

        Attachment(
            meta = AttachmentMeta(
                name = name,
                bytes = raw.size,
                thumbnail = Base64.encodeToString(thumb, Base64.NO_WRAP),
                ocr = ocr,
            ),
            base64 = Base64.encodeToString(full, Base64.NO_WRAP),
            mime = "image/jpeg",
            width = width,
            height = height,
        )
    }

    private fun decodeScaled(raw: ByteArray, width: Int, height: Int): Bitmap? {
        // Sample down first so a 12 MP photo never allocates at full size.
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= MAX_EDGE) sample *= 2

        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, options) ?: return null
        return if (maxOf(decoded.width, decoded.height) > MAX_EDGE) decoded.scaledTo(MAX_EDGE) else decoded
    }

    private fun Bitmap.scaledTo(edge: Int): Bitmap {
        val longest = maxOf(width, height)
        if (longest <= edge) return this
        val ratio = edge.toFloat() / longest
        return Bitmap.createScaledBitmap(
            this,
            (width * ratio).toInt().coerceAtLeast(1),
            (height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    private fun Bitmap.toJpeg(quality: Int): ByteArray =
        ByteArrayOutputStream().use { out ->
            compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        }

    /**
     * OCR is a bonus, not the point of attaching: a photo of a dog has no text
     * and that is not a failure, so recognition errors come back as "".
     */
    private suspend fun readText(bitmap: Bitmap): String {
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            OcrSense.tidy(recognizer.process(InputImage.fromBitmap(bitmap, 0)).await().text)
        } catch (error: Exception) {
            ""
        } finally {
            recognizer.close()
        }
    }

    private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { result -> cont.resume(result) }
        addOnFailureListener { error -> cont.resumeWithException(error) }
    }
}

/* --------------------------------------------------------------- storage */

fun AttachmentMeta.toJson(): JSONObject = JSONObject()
    .put("name", name)
    .put("bytes", bytes)
    .put("thumb", thumbnail)
    .put("ocr", ocr)

fun attachmentFromJson(json: JSONObject): AttachmentMeta = AttachmentMeta(
    name = json.optString("name", "image"),
    bytes = json.optInt("bytes", 0),
    thumbnail = json.optString("thumb", ""),
    ocr = json.optString("ocr", ""),
)
