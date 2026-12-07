package com.frames.camera.capture

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes developed frames to DCIM/Frames, keeping the camera's exposure metadata. */
object PhotoSaver {
    private const val TAG = "FramesSaver"
    private const val FOLDER = "DCIM/Frames"

    fun save(context: Context, bitmap: Bitmap, originalJpeg: ByteArray?, description: String): Uri {
        val now = System.currentTimeMillis()
        val name = fileName(now)
        val tmp = File(context.cacheDir, "$name.jpg")
        try {
            FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            writeExif(tmp, originalJpeg, description, bitmap.width, bitmap.height, now)
            return publish(context, tmp, name, now, bitmap.width, bitmap.height)
        } finally {
            tmp.delete()
        }
    }

    /** Fallback when developing fails: keep the shot exactly as the camera produced it. */
    fun saveOriginal(context: Context, jpeg: ByteArray): Uri {
        val now = System.currentTimeMillis()
        val name = fileName(now) + "_ORIGINAL"
        val tmp = File(context.cacheDir, "$name.jpg")
        try {
            tmp.writeBytes(jpeg)
            return publish(context, tmp, name, now, 0, 0)
        } finally {
            tmp.delete()
        }
    }

    /** Most recent photo this app saved (only our own files are visible without extra permissions). */
    fun latest(context: Context): Uri? {
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection = "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        return try {
            context.contentResolver.query(
                collection, projection, selection, arrayOf("$FOLDER%"),
                "${MediaStore.Images.Media.DATE_ADDED} DESC",
            )?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(collection, c.getLong(0)) else null }
        } catch (e: Exception) {
            null
        }
    }

    fun thumbnail(context: Context, uri: Uri, size: Int): Bitmap? = try {
        context.contentResolver.loadThumbnail(uri, Size(size, size), null)
    } catch (e: Exception) {
        null
    }

    private fun fileName(time: Long) =
        "FRAMES_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(time))

    private fun publish(context: Context, file: File, name: String, time: Long, width: Int, height: Int): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, FOLDER)
            put(MediaStore.Images.Media.DATE_TAKEN, time)
            if (width > 0) {
                put(MediaStore.Images.Media.WIDTH, width)
                put(MediaStore.Images.Media.HEIGHT, height)
            }
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create a gallery entry")
        try {
            val out = resolver.openOutputStream(uri) ?: throw IOException("Could not open the gallery entry")
            out.use { o -> file.inputStream().use { it.copyTo(o) } }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun writeExif(file: File, originalJpeg: ByteArray?, description: String, width: Int, height: Int, time: Long) {
        try {
            val exif = ExifInterface(file)
            if (originalJpeg != null) {
                val src = ExifInterface(ByteArrayInputStream(originalJpeg))
                for (tag in COPIED_TAGS) src.getAttribute(tag)?.let { exif.setAttribute(tag, it) }
            }
            if (exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) {
                val stamp = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(time))
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp)
                exif.setAttribute(ExifInterface.TAG_DATETIME, stamp)
            }
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, width.toString())
            exif.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, height.toString())
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Frames")
            exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, description)
            exif.saveAttributes()
        } catch (e: Exception) {
            Log.w(TAG, "EXIF write failed", e)
        }
    }

    private val COPIED_TAGS = arrayOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_SHUTTER_SPEED_VALUE,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_EXPOSURE_MODE,
        ExifInterface.TAG_METERING_MODE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_LIGHT_SOURCE,
        ExifInterface.TAG_BRIGHTNESS_VALUE,
        ExifInterface.TAG_SCENE_CAPTURE_TYPE,
        ExifInterface.TAG_LENS_MAKE,
        ExifInterface.TAG_LENS_MODEL,
    )
}
