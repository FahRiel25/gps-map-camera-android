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
import java.text.SimpleDateFormat
import java.util.*

data class LocationStampData(
    val latitude: Double,
    val longitude: Double,
    val address: String,
    val projectNote: String = "",
    val mapBitmap: Bitmap?
)

object ImageOverlayHelper {

    fun burnWatermarkToPhoto(originalBitmap: Bitmap, stampData: LocationStampData): Bitmap {
        val resultBitmap = originalBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(resultBitmap)
        val width = resultBitmap.width.toFloat()
        val height = resultBitmap.height.toFloat()

        val hasNote = stampData.projectNote.isNotBlank()
        val margin = width * 0.03f
        val boxHeight = if (hasNote) height * 0.23f else height * 0.20f
        val boxBottom = height - (height * 0.025f)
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
            color = Color.parseColor("#FACC15") // Kuning terang agar mudah terbaca
            textSize = width * 0.025f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        val detailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = width * 0.023f
        }

        val currentTime = SimpleDateFormat("dd MMM yyyy • HH:mm:ss 'WIB'", Locale("id", "ID")).format(Date())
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
     * Menyimpan hasil foto ke MediaStore (Pictures/GPSMapCamera) dan mengembalikan Uri file-nya.
     */
    fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Uri? {
        val filename = "GPS_CAM_${System.currentTimeMillis()}.jpg"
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