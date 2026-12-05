package com.fahriel.gpsmapcamera

import android.graphics.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

object OsmMapHelper {

    /**
     * Mengunduh grid 3x3 tile OSM di sekitar koordinat GPS, memotong area 300x300 px
     * agar titik koordinat selalu berada tepat di tengah peta, lalu menggambar
     * ikon pin lokasi bergaya Google Maps dengan ujung tepat di titik tengah.
     */
    suspend fun fetchMiniMapWithPin(lat: Double, lon: Double, zoom: Int = 16): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val tileSize = 256
            val n = 2.0.pow(zoom.toDouble())
            val maxTileIndex = n.toInt()

            val xExact = (lon + 180.0) / 360.0 * n
            val latRad = Math.toRadians(lat)
            val yExact = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n

            val centerTileX = floor(xExact).toInt()
            val centerTileY = floor(yExact).toInt()

            // Posisi piksel titik koordinat relatif terhadap tile tengah
            val offsetInCenterTileX = ((xExact - centerTileX) * tileSize).toFloat()
            val offsetInCenterTileY = ((yExact - centerTileY) * tileSize).toFloat()

            // Unduh 9 tile (grid 3x3: dx = -1..1, dy = -1..1) secara paralel
            val stitchedBitmap = Bitmap.createBitmap(tileSize * 3, tileSize * 3, Bitmap.Config.ARGB_8888)
            val stitchCanvas = Canvas(stitchedBitmap)
            stitchCanvas.drawColor(Color.parseColor("#E2E8F0"))

            val tileJobs = (-1..1).flatMap { dy ->
                (-1..1).map { dx ->
                    async {
                        val wrappedX = ((centerTileX + dx) % maxTileIndex + maxTileIndex) % maxTileIndex
                        val clampedY = (centerTileY + dy).coerceIn(0, maxTileIndex - 1)
                        val tileBmp = downloadSingleTile(zoom, wrappedX, clampedY)
                        Triple(dx, dy, tileBmp)
                    }
                }
            }

            tileJobs.awaitAll().forEach { (dx, dy, bmp) ->
                if (bmp != null) {
                    val left = (dx + 1) * tileSize.toFloat()
                    val top = (dy + 1) * tileSize.toFloat()
                    stitchCanvas.drawBitmap(bmp, left, top, null)
                }
            }

            // Hitung posisi piksel titik koordinat di dalam kanvas 3x3 (768x768)
            val exactGlobalX = (tileSize + offsetInCenterTileX).toInt()
            val exactGlobalY = (tileSize + offsetInCenterTileY).toInt()

            // Potong (crop) kotak 300x300 px dengan pusat tepat di titik koordinat
            val cropSize = 300
            val halfCrop = cropSize / 2
            val cropLeft = (exactGlobalX - halfCrop).coerceIn(0, stitchedBitmap.width - cropSize)
            val cropTop = (exactGlobalY - halfCrop).coerceIn(0, stitchedBitmap.height - cropSize)

            val centeredMap = Bitmap.createBitmap(stitchedBitmap, cropLeft, cropTop, cropSize, cropSize)
            val canvas = Canvas(centeredMap)

            // Gambar Ikon Pin Google Maps dengan ujung lancip tepat di tengah (150, 150)
            val pinTipX = cropSize / 2f
            val pinTipY = cropSize / 2f
            drawGoogleStylePin(canvas, pinTipX, pinTipY)

            // Gambar border tipis di tepi peta mini
            val borderPaint = Paint().apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeWidth = 4f
            }
            canvas.drawRect(0f, 0f, cropSize.toFloat(), cropSize.toFloat(), borderPaint)

            centeredMap
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun downloadSingleTile(zoom: Int, x: Int, y: Int): Bitmap? {
        return try {
            val tileUrl = "https://tile.openstreetmap.org/$zoom/$x/$y.png"
            val connection = URL(tileUrl).openConnection() as HttpURLConnection
            connection.setRequestProperty("User-Agent", "GPSMapCamera-StudentProject/1.0")
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            connection.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Menggambar ikon pin lokasi bergaya Google Maps (teardrop merah + lingkaran dalam)
     * di mana ujung bawah pin menunjuk persis ke (tipX, tipY).
     */
    private fun drawGoogleStylePin(canvas: Canvas, tipX: Float, tipY: Float) {
        val radius = 17f
        val pinHeight = 46f
        val circleCenterY = tipY - (pinHeight - radius)

        // 1. Bayangan elips di titik ujung pin pada permukaan peta
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(95, 15, 23, 42)
            style = Paint.Style.FILL
        }
        canvas.drawOval(
            RectF(tipX - 11f, tipY - 4f, tipX + 11f, tipY + 4f),
            shadowPaint
        )

        // 2. Bentuk tetesan air (Teardrop) pin merah
        val pinPath = Path().apply {
            moveTo(tipX, tipY)
            // Kurva sisi kiri dari ujung bawah naik ke kepala lingkaran
            cubicTo(
                tipX - radius * 0.45f, tipY - pinHeight * 0.34f,
                tipX - radius, circleCenterY + radius * 0.45f,
                tipX - radius, circleCenterY
            )
            // Busur setengah lingkaran bagian atas kepala pin (180° dari kiri ke kanan)
            arcTo(
                RectF(
                    tipX - radius,
                    circleCenterY - radius,
                    tipX + radius,
                    circleCenterY + radius
                ),
                180f,
                180f,
                false
            )
            // Kurva sisi kanan turun kembali ke ujung bawah
            cubicTo(
                tipX + radius, circleCenterY + radius * 0.45f,
                tipX + radius * 0.45f, tipY - pinHeight * 0.34f,
                tipX, tipY
            )
            close()
        }

        val pinFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EA4335") // Merah khas Google Maps Pin
            style = Paint.Style.FILL
        }
        canvas.drawPath(pinPath, pinFillPaint)

        // Garis tepi putih tipis agar pin kontras di atas warna peta apa pun
        val pinStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        canvas.drawPath(pinPath, pinStrokePaint)

        // 3. Lingkaran dalam berwarna merah gelap / putih khas pin Google Maps
        val innerHolePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8B1A10")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(tipX, circleCenterY, radius * 0.40f, innerHolePaint)
    }
}