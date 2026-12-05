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
    val address: String,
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

        val hasNote = stampData.projectNote.isNotBlank()
        val margin = width * 0.035f
        // Proporsi tinggi kotak yang pas untuk rasio full portrait (16:9 / 20:9)
        val boxHeight = if (hasNote) height * 0.17f else height * 0.145f
        val boxBottom = height - (height * 0.02f)
        val boxTop = boxBottom - boxHeight

        // 1. Background gelap semi-transparan dengan sudut membulat
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(185, 15, 23, 42)
            style = Paint.Style.FILL
        }
        val rect = RectF(margin, boxTop, width - margin, boxBottom)
        canvas.drawRoundRect(rect, 28f, 28f, bgPaint)

        // 2. Tempel Mini Map di sisi kiri dalam kartu
        val padding = boxHeight * 0.10f
        val mapSize = (boxHeight - (padding * 2)).toInt()
        val mapLeft = margin + padding
        val mapTop = boxTop + padding

        stampData.mapBitmap?.let { mapBmp ->
            val scaledMap = Bitmap.createScaledBitmap(mapBmp, mapSize, mapSize, true)
            canvas.drawBitmap(scaledMap, mapLeft, mapTop, null)
        }

        // 3. Siapkan TextPaint untuk Alamat, Catatan Proyek, & Koordinat
        val textLeft = mapLeft + mapSize + padding
        val textMaxWidth = (width - margin - padding - textLeft).toInt().coerceAtLeast(100)

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = width * 0.029f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FACC15")
            textSize = width * 0.025f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val detailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = width * 0.023f
        }

        val captureDate = Date(stampData.timestampMillis)
        val currentTime = SimpleDateFormat("dd MMM yyyy • HH:mm:ss 'WIB'", Locale("id", "ID")).format(captureDate)
        val coordText = String.format(Locale.US, "Lat %.6f, Long %.6f", stampData.latitude, stampData.longitude)

        canvas.save()
        canvas.translate(textLeft, mapTop)

        // Render Alamat (maksimal 2 baris)
        val addressLayout = StaticLayout.Builder
            .obtain(stampData.address, 0, stampData.address.length, titlePaint, textMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(2)
            .build()
        addressLayout.draw(canvas)

        var offsetY = addressLayout.height + (padding * 0.35f)

        // Render Catatan Proyek jika diisi
        if (hasNote) {
            val formattedNote = "Catatan: ${stampData.projectNote.trim()}"
            val noteLayout = StaticLayout.Builder
                .obtain(formattedNote, 0, formattedNote.length, notePaint, textMaxWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(2)
                .build()
            canvas.save()
            canvas.translate(0f, offsetY)
            noteLayout.draw(canvas)
            canvas.restore()

            offsetY += noteLayout.height + (padding * 0.35f)
        }

        // Render Koordinat & Waktu
        val metaText = "$coordText\n$currentTime"
        val metaLayout = StaticLayout.Builder
            .obtain(metaText, 0, metaText.length, detailPaint, textMaxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(5f, 1.0f)
            .build()

        canvas.translate(0f, offsetY)
        metaLayout.draw(canvas)
        canvas.restore()

        return resultBitmap
    }

    /**
     * Menyimpan hasil foto ke MediaStore (Pictures/GPSMapCamera) sekaligus menyematkan
     * metadata EXIF GPS (Latitude, Longitude, DateTimeOriginal) ke header file JPG.
     */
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
            // 1. Tulis stream gambar JPG
            resolver.openOutputStream(uri)?.use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }

            // 2. Sematkan metadata EXIF GPS & Timestamp langsung ke file JPG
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

            // 3. Publikasikan file ke Galeri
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