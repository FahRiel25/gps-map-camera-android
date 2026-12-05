package com.fahriel.gpsmapcamera

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.*
import kotlin.math.floor

data class ResolvedLocationDetails(
    val headerTitle: String,   // Contoh: "Kecamatan Pangkur, Jawa Timur, Indonesia"
    val fullAddress: String,   // Contoh: "GG3W+8PG, Dusun Paras, Paras, Kec. Pangkur, Kabupaten Ngawi, Jawa Timur 63282, Indonesia"
    val plusCode: String       // Contoh: "6P4HGG3W+5G"
)

object LocationDetailsHelper {

    @Suppress("DEPRECATION")
    suspend fun resolveLocationDetails(context: Context, lat: Double, lon: Double): ResolvedLocationDetails =
        withContext(Dispatchers.IO) {
            val plusCode = encodePlusCode(lat, lon)
            try {
                val geocoder = Geocoder(context, Locale("id", "ID"))
                val addr: Address? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    var result: Address? = null
                    geocoder.getFromLocation(lat, lon, 1) { addresses ->
                        result = addresses.firstOrNull()
                    }
                    delay(400)
                    result
                } else {
                    geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                }

                if (addr != null) {
                    val rawSubLocality = addr.locality ?: addr.subAdminArea ?: ""
                    val formattedSubLocality = when {
                        rawSubLocality.startsWith("Kec.", ignoreCase = true) ->
                            rawSubLocality.replaceFirst("Kec.", "Kecamatan", ignoreCase = true)
                        rawSubLocality.isNotBlank() &&
                        !rawSubLocality.startsWith("Kecamatan", ignoreCase = true) &&
                        !rawSubLocality.startsWith("Kabupaten", ignoreCase = true) &&
                        !rawSubLocality.startsWith("Kota", ignoreCase = true) ->
                            "Kecamatan $rawSubLocality"
                        else -> rawSubLocality
                    }

                    val province = addr.adminArea ?: ""
                    val country = addr.countryName ?: "Indonesia"

                    val header = listOf(formattedSubLocality, province, country)
                        .filter { it.isNotBlank() }
                        .joinToString(", ")

                    val fullAddr = addr.getAddressLine(0) ?: header
                    ResolvedLocationDetails(
                        headerTitle = header.ifBlank { "Lokasi Terdeteksi" },
                        fullAddress = fullAddr,
                        plusCode = plusCode
                    )
                } else {
                    ResolvedLocationDetails(
                        headerTitle = "Mencari Wilayah...",
                        fullAddress = String.format(Locale.US, "Koordinat %.6f°, %.6f°", lat, lon),
                        plusCode = plusCode
                    )
                }
            } catch (e: Exception) {
                ResolvedLocationDetails(
                    headerTitle = "Lokasi GPS Aktif",
                    fullAddress = String.format(Locale.US, "Koordinat %.6f°, %.6f°", lat, lon),
                    plusCode = plusCode
                )
            }
        }

    /**
     * Menghitung 10-karakter Open Location Code (Plus Code) standar Google
     * secara offline dari koordinat Latitude & Longitude.
     */
    fun encodePlusCode(latitude: Double, longitude: Double): String {
        val alphabet = "23456789CFGHJMPQRVWX"
        var lat = latitude.coerceIn(-90.0, 90.0)
        if (lat == 90.0) lat -= 1e-6

        var lon = longitude
        while (lon < -180.0) lon += 360.0
        while (lon >= 180.0) lon -= 360.0

        var adjustedLat = lat + 90.0
        var adjustedLon = lon + 180.0

        val resolutions = doubleArrayOf(20.0, 1.0, 0.05, 0.0025, 0.000125)
        val sb = StringBuilder()

        for (i in resolutions.indices) {
            val res = resolutions[i]
            val latDigit = floor(adjustedLat / res).toInt().coerceIn(0, 19)
            val lonDigit = floor(adjustedLon / res).toInt().coerceIn(0, 19)

            adjustedLat -= latDigit * res
            adjustedLon -= lonDigit * res

            sb.append(alphabet[latDigit])
            sb.append(alphabet[lonDigit])

            if (i == 3) {
                sb.append('+')
            }
        }
        return sb.toString()
    }
}