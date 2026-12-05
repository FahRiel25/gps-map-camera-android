package com.fahriel.gpsmapcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.location.Geocoder
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.android.gms.location.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                GpsCameraScreen()
            }
        }
    }
}

@Composable
fun GpsCameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    var hasPermissions by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        hasPermissions = perms[Manifest.permission.CAMERA] == true &&
                perms[Manifest.permission.ACCESS_FINE_LOCATION] == true
    }

    LaunchedEffect(Unit) {
        if (!hasPermissions) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    if (!hasPermissions) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Button(onClick = {
                permissionLauncher.launch(
                    arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
                )
            }) {
                Text("Izinkan Kamera & Lokasi GPS")
            }
        }
        return
    }

    // State Lokasi & Peta Mini
    var latitude by remember { mutableDoubleStateOf(0.0) }
    var longitude by remember { mutableDoubleStateOf(0.0) }
    var address by remember { mutableStateOf("Mencari sinyal GPS...") }
    var miniMapBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isCapturing by remember { mutableStateOf(false) }

    // State Kontrol Kamera: Lensa, Flash, dan Zoom
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(4f) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }

    val previewView = remember { PreviewView(context) }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .build()
    }

    // Bind & Re-bind CameraX setiap kali lensFacing berubah
    LaunchedEffect(lensFacing) {
        val cameraProvider = withContext(Dispatchers.IO) {
            ProcessCameraProvider.getInstance(context).get()
        }
        val preview = Preview.Builder().build().also {
            it.surfaceProvider = previewView.surfaceProvider
        }
        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        try {
            cameraProvider.unbindAll()
            val camera = cameraProvider.bindToLifecycle(
                lifecycleOwner,
                cameraSelector,
                preview,
                imageCapture
            )
            cameraControl = camera.cameraControl

            // Ambil rentang zoom dari sensor kamera aktif & reset ke 1.0x
            val zoomState = camera.cameraInfo.zoomState.value
            minZoomRatio = zoomState?.minZoomRatio ?: 1f
            maxZoomRatio = zoomState?.maxZoomRatio ?: 4f
            zoomRatio = 1f
            camera.cameraControl.setZoomRatio(1f)

            // Matikan flash otomatis saat beralih ke kamera depan
            if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                flashMode = ImageCapture.FLASH_MODE_OFF
            }
            imageCapture.flashMode = flashMode
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // Sinkronisasi mode flash saat tombol flash ditekan
    LaunchedEffect(flashMode) {
        imageCapture.flashMode = flashMode
    }

    // Update GPS Real-Time
    DisposableEffect(Unit) {
        val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 4000L)
            .setMinUpdateDistanceMeters(5f)
            .build()

        val locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                latitude = loc.latitude
                longitude = loc.longitude

                coroutineScope.launch {
                    val resolvedAddress = resolveAddress(context, loc.latitude, loc.longitude)
                    if (resolvedAddress != null) address = resolvedAddress

                    val mapBmp = OsmMapHelper.fetchMiniMapWithPin(loc.latitude, loc.longitude)
                    if (mapBmp != null) miniMapBitmap = mapBmp
                }
            }
        }

        @SuppressLint("MissingPermission")
        fun startUpdates() {
            fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, Looper.getMainLooper())
        }
        startUpdates()

        onDispose {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Mendukung Pinch-to-Zoom langsung pada layar kamera
            .pointerInput(minZoomRatio, maxZoomRatio) {
                detectTransformGestures { _, _, zoomChange, _ ->
                    val updatedZoom = (zoomRatio * zoomChange).coerceIn(minZoomRatio, maxZoomRatio)
                    zoomRatio = updatedZoom
                    cameraControl?.setZoomRatio(updatedZoom)
                }
            }
    ) {
        // 1. Live CameraX Preview
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { previewView }
        )

        // 2. Bar Kontrol Atas (Flash & Switch Kamera)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Tombol Mode Flash (Nonaktif saat kamera depan)
            IconButton(
                onClick = {
                    if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        flashMode = when (flashMode) {
                            ImageCapture.FLASH_MODE_OFF -> ImageCapture.FLASH_MODE_ON
                            ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_AUTO
                            else -> ImageCapture.FLASH_MODE_OFF
                        }
                    } else {
                        Toast.makeText(context, "Flash hanya tersedia pada kamera belakang", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0x880F172A))
            ) {
                val flashIcon = when (flashMode) {
                    ImageCapture.FLASH_MODE_ON -> Icons.Rounded.FlashOn
                    ImageCapture.FLASH_MODE_AUTO -> Icons.Rounded.FlashAuto
                    else -> Icons.Rounded.FlashOff
                }
                Icon(
                    imageVector = flashIcon,
                    contentDescription = "Mode Flash",
                    tint = if (flashMode == ImageCapture.FLASH_MODE_OFF) Color.White else Color(0xFFFACC15)
                )
            }

            // Indikator Rasio Zoom Aktif
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0x880F172A))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Text(
                    text = String.format(Locale.US, "%.1fx", zoomRatio),
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            // Tombol Switch Kamera Depan / Belakang
            IconButton(
                onClick = {
                    lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                        CameraSelector.LENS_FACING_FRONT
                    } else {
                        CameraSelector.LENS_FACING_BACK
                    }
                },
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0x880F172A))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cameraswitch,
                    contentDescription = "Ganti Kamera",
                    tint = Color.White
                )
            }
        }

        // 3. Kontrol Bawah: Preset Zoom, Kartu GPS Overlay, & Tombol Jepret
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Tombol Cepat Preset Zoom (1x, 2x, 3x)
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0x880F172A))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val zoomPresets = listOf(1f, 2f, 3f).filter { it <= maxZoomRatio }
                zoomPresets.forEach { preset ->
                    val isSelected = kotlin.math.abs(zoomRatio - preset) < 0.15f
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) Color(0xFFEF4444) else Color.Transparent)
                            .clickable {
                                zoomRatio = preset
                                cameraControl?.setZoomRatio(preset)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${preset.toInt()}x",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Kartu Informasi Lokasi Live
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xB80F172A))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.DarkGray),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = miniMapBitmap
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Mini Map",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Text("Peta...", color = Color.White, fontSize = 11.sp)
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = address,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = String.format(Locale.US, "Lat: %.6f, Long: %.6f", latitude, longitude),
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.sp
                    )
                    val timeNow = remember(latitude, longitude) {
                        SimpleDateFormat("dd MMM yyyy • HH:mm 'WIB'", Locale("id", "ID")).format(Date())
                    }
                    Text(
                        text = timeNow,
                        color = Color(0xFF94A3B8),
                        fontSize = 11.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Tombol Shutter Kamera
            Button(
                onClick = {
                    if (isCapturing) return@Button
                    isCapturing = true

                    val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT

                    imageCapture.takePicture(
                        ContextCompat.getMainExecutor(context),
                        object : ImageCapture.OnImageCapturedCallback() {
                            override fun onCaptureSuccess(image: ImageProxy) {
                                val processedBitmap = imageProxyToRotatedBitmap(image, isFrontCamera = isFront)
                                image.close()

                                coroutineScope.launch(Dispatchers.Default) {
                                    val stampData = LocationStampData(
                                        latitude = latitude,
                                        longitude = longitude,
                                        address = address,
                                        mapBitmap = miniMapBitmap
                                    )
                                    val finalPhoto = ImageOverlayHelper.burnWatermarkToPhoto(processedBitmap, stampData)
                                    val saved = ImageOverlayHelper.saveBitmapToGallery(context, finalPhoto)

                                    withContext(Dispatchers.Main) {
                                        isCapturing = false
                                        val msg = if (saved) "Foto tersimpan di Pictures/GPSMapCamera" else "Gagal menyimpan foto"
                                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }

                            override fun onError(exception: ImageCaptureException) {
                                isCapturing = false
                                Toast.makeText(context, "Gagal memotret: ${exception.message}", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                },
                modifier = Modifier
                    .size(72.dp)
                    .border(4.dp, Color.White, CircleShape),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isCapturing) Color.Gray else Color(0xFFEF4444)
                ),
                contentPadding = PaddingValues(0.dp)
            ) {}
        }
    }
}

private fun imageProxyToRotatedBitmap(image: ImageProxy, isFrontCamera: Boolean): Bitmap {
    val rawBitmap = image.toBitmap()
    val rotation = image.imageInfo.rotationDegrees
    val matrix = Matrix().apply {
        if (rotation != 0) postRotate(rotation.toFloat())
        // Balik horizontal khusus kamera depan agar hasil foto tidak mirror/terbalik
        if (isFrontCamera) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
}

@Suppress("DEPRECATION")
private suspend fun resolveAddress(context: android.content.Context, lat: Double, lon: Double): String? =
    withContext(Dispatchers.IO) {
        try {
            val geocoder = Geocoder(context, Locale("id", "ID"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                var resultAddr: String? = null
                geocoder.getFromLocation(lat, lon, 1) { addresses ->
                    resultAddr = addresses.firstOrNull()?.getAddressLine(0)
                }
                kotlinx.coroutines.delay(400)
                resultAddr
            } else {
                geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()?.getAddressLine(0)
            }
        } catch (e: Exception) {
            null
        }
    }