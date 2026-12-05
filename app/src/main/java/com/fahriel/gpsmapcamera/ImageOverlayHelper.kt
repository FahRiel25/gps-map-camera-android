package com.fahriel.gpsmapcamera

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.*

data class LocationStampData(
    val latitude: Double,
    val longitude: Double,
    val headerTitle: String,
    val address: String,
    val plusCode: String,
    val projectNote: String = "",
    val timestampMillis: Long = System.currentTimeMillis(),
    val mapBitmap: Bitmap?
)

object ImageOverlayHelper {

    fun burnWatermarkToPhoto(originalBitmap: Bitmap, stampData: LocationStampData): Bitmap {
        val resultBitmap = originalBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(resultBitmap)
        val width = resultBitmap.width.toFloat()
        val height = resultBitmap.height.toFloat()
        val shortSide = minOf(width, height)

        val hasNote = stampData.projectNote.isNotBlank()
        val margin = shortSide * 0.030f

        // Tinggi kotak disesuaikan agar menampung Header + Alamat + Lat/Long + Plus Code + GMT +07:00
        val targetBoxHeight = if (hasNote) shortSide * 0.42f else shortSide * 0.36f
        val boxHeight = targetBoxHeight.coerceAtMost(height * 0.34f)
        val boxBottom = height - (shortSide * 0.030f)
        val boxTop = boxBottom - boxHeight

        // 1. Background gelap semi-transparan dengan sudut membulat
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 15, 23, 42)
            style = Paint.Style.FILL
        }
        val rect = RectF(margin, boxTop, width - margin, boxBottom)
        canvas.drawRoundRect(rect, 26f, 26f, bgPaint)

        // 2. Tempel Mini Map di sisi kiri dalam kartu
        val padding = boxHeight * 0.08f
        val mapSize = (boxHeight - (padding * 2)).toInt()
        val mapLeft = margin + padding
        val mapTop = boxTop + padding

        stampData.mapBitmap?.let { mapBmp ->
            val scaledMap = Bitmap.createScaledBitmap(mapBmp, mapSize, mapSize, true)
            canvas.drawBitmap(scaledMap, mapLeft, mapTop, null)
        }

        // 3. Siapkan TextPaint sesuai referensi visual
        val textLeft = mapLeft + mapSize + (padding * 1.1f)
        val textMaxWidth = (width - margin - padding - textLeft).toInt().coerceAtLeast(100)

        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = shortSide * 0.033f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val detailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F1F5F9")
            textSize = shortSide * 0.023f
        }

        val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = shortSide * 0.023f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val captureDate = Date(stampData.timestampMillis)
        val timeFormat = SimpleDateFormat("dd MMM yyyy • HH:mm:ss 'GMT' XXX", Locale("id", "ID")).apply {
            timeZone = TimeZone.getTimeZone("Asia/Jakarta")
        }
        val currentTime = timeFormat.format(captureDate)
        val coordText = String.format(Locale.US, "Lat %.6f° Long %.6f°", stampData.latitude, stampData.longitude)
        val plusCodeText = "Plus Code : ${stampData.plusCode}"

        canvas.save()
        canvas.translate(textLeft, mapTop)

        // Baris 1: Judul Wilayah Besar & Bold (contoh: "Kecamatan Pangkur, Jawa Timur, Indonesia")
        val headerLayout = StaticLayout.Builder
            .obtain(stampData.headerTitle, 0, stampData.headerTitle.length, headerPaint, textMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(1)
            .build()
        headerLayout.draw(canvas)

        var offsetY = headerLayout.height + (padding * 0.25f)

        // Baris 2-3: Alamat Lengkap (maksimal 2 baris)
        val addressLayout = StaticLayout.Builder
            .obtain(stampData.address, 0, stampData.address.length, detailPaint, textMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(2)
            .setLineSpacing(3f, 1.0f)
            .build()
        canvas.save()
        canvas.translate(0f, offsetY)
        addressLayout.draw(canvas)
        canvas.restore()

        offsetY += addressLayout.height + (padding * 0.25f)

        // Baris 4-6: Lat/Long°, Plus Code, & Waktu GMT +07:00
        val metaText = "$coordText\n$plusCodeText\n$currentTime"
        val metaLayout = StaticLayout.Builder
            .obtain(metaText, 0, metaText.length, detailPaint, textMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(4f, 1.0f)
            .build()
        canvas.save()
        canvas.translate(0f, offsetY)
        metaLayout.draw(canvas)
        canvas.restore()

        offsetY += metaLayout.height + (padding * 0.25f)

        // Baris Opsional: Catatan Proyek jika diisi
        if (hasNote) {
            val formattedNote = "Catatan: ${stampData.projectNote.trim()}"
            val noteLayout = StaticLayout.Builder
                .obtain(formattedNote, 0, formattedNote.length, notePaint, textMaxWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(1)
                .build()
            canvas.save()
            canvas.translate(0f, offsetY)
            noteLayout.draw(canvas)
            canvas.restore()
        }

        canvas.restore()
        return resultBitmap
    }

    fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        latitude: Double,
        longitude: Double,
        timestampMillis: Long = System.currentTimeMillis()
    ): Uri? {
        val filename = "GPS_CAM_$timestampMillis.jpg"
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/GPSMapCamera")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues) ?: return null

        return try {
            resolver.openOutputStream(uri)?.use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }

            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                if (latitude != 0.0 || longitude != 0.0) {
                    exif.setLatLong(latitude, longitude)
                }

                val exifDateFormat = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
                val formattedExifDate = exifDateFormat.format(Date(timestampMillis))
                exif.setAttribute(ExifInterface.TAG_DATETIME, formattedExifDate)
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, formattedExifDate)
                exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, formattedExifDate)
                exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+07:00")
                exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
                exif.saveAttributes()
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentValues.clear()
                contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, contentValues, null, null)
            }
            uri
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}