package com.fahriel.gpsmapcamera

import android.graphics.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

object OsmMapHelper {

    /**
     * Mengonversi Latitude/Longitude menjadi koordinat tile OSM & mengunduh gambarnya,
     * lalu menggambar marker pin merah di posisi titik koordinat yang akurat.
     */
    suspend fun fetchMiniMapWithPin(lat: Double, lon: Double, zoom: Int = 16): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val n = 2.0.pow(zoom.toDouble())
            val xExact = (lon + 180.0) / 360.0 * n
            val latRad = Math.toRadians(lat)
            val yExact = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n

            val xTile = floor(xExact).toInt()
            val yTile = floor(yExact).toInt()

            // Posisi piksel relatif titik koordinat di dalam tile 256x256
            val pixelX = ((xExact - xTile) * 256).toFloat()
            val pixelY = ((yExact - yTile) * 256).toFloat()

            val tileUrl = "https://tile.openstreetmap.org/$zoom/$xTile/$yTile.png"
            val connection = URL(tileUrl).openConnection() as HttpURLConnection
            connection.setRequestProperty("User-Agent", "GPSMapCamera-StudentProject/1.0")
            connection.connectTimeout = 5000
            connection.readTimeout = 5000

            val rawTile = connection.inputStream.use { BitmapFactory.decodeStream(it) } ?: return@withContext null
            val resultBitmap = rawTile.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(resultBitmap)

            // Gambar lingkaran luar putih (border pin)
            val outerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            canvas.drawCircle(pixelX, pixelY, 16f, outerPaint)

            // Gambar lingkaran dalam merah (titik lokasi)
            val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#EF4444")
                style = Paint.Style.FILL
            }
            canvas.drawCircle(pixelX, pixelY, 11f, innerPaint)

            // Gambar border peta mini
            val borderPaint = Paint().apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 4f
            }
            canvas.drawRect(0f, 0f, resultBitmap.width.toFloat(), resultBitmap.height.toFloat(), borderPaint)

            resultBitmap
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}