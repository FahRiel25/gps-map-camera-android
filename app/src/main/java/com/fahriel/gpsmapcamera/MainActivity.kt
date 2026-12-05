package com.fahriel.gpsmapcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.location.Geocoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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

    // State Catatan Proyek & Preview Foto In-App
    var projectNote by remember { mutableStateOf("") }
    var showNoteDialog by remember { mutableStateOf(false) }
    var lastCapturedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var lastCapturedFullBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var lastCapturedUri by remember { mutableStateOf<Uri?>(null) }
    var lastCapturedCaption by remember { mutableStateOf("") }
    var showPhotoPreview by remember { mutableStateOf(false) }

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

            val zoomState = camera.cameraInfo.zoomState.value
            minZoomRatio = zoomState?.minZoomRatio ?: 1f
            maxZoomRatio = zoomState?.maxZoomRatio ?: 4f
            zoomRatio = 1f
            camera.cameraControl.setZoomRatio(1f)

            if (lensFacing == CameraSelector.LENS_FACING_FRONT) {
                flashMode = ImageCapture.FLASH_MODE_OFF
            }
            imageCapture.flashMode = flashMode
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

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

    // Dialog Input Catatan Proyek
    if (showNoteDialog) {
        var tempNote by remember { mutableStateOf(projectNote) }
        AlertDialog(
            onDismissRequest = { showNoteDialog = false },
            title = { Text("Catatan Proyek / Keterangan") },
            text = {
                OutlinedTextField(
                    value = tempNote,
                    onValueChange = { tempNote = it },
                    placeholder = { Text("Contoh: Pemasangan ODP Blok B") },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    projectNote = tempNote.trim()
                    showNoteDialog = false
                }) {
                    Text("Simpan")
                }
            },
            dismissButton = {
                if (projectNote.isNotEmpty()) {
                    TextButton(onClick = {
                        projectNote = ""
                        showNoteDialog = false
                    }) {
                        Text("Hapus", color = Color(0xFFEF4444))
                    }
                } else {
                    TextButton(onClick = { showNoteDialog = false }) {
                        Text("Batal")
                    }
                }
            }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(minZoomRatio, maxZoomRatio, showPhotoPreview) {
                if (!showPhotoPreview) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        val updatedZoom = (zoomRatio * zoomChange).coerceIn(minZoomRatio, maxZoomRatio)
                        zoomRatio = updatedZoom
                        cameraControl?.setZoomRatio(updatedZoom)
                    }
                }
            }
    ) {
        // 1. Live CameraX Preview
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { previewView }
        )

        // 2. Bar Kontrol Atas (Flash, Zoom Badge, & Switch Kamera)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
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

        // 3. Kontrol Bawah: Preset Zoom, Kartu GPS Overlay, & Baris Shutter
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
                    .clickable { showNoteDialog = true }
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
                    if (projectNote.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "Catatan: $projectNote",
                            color = Color(0xFFFACC15),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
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

            // Baris Bawah: [Thumbnail Preview In-App] --- [Tombol Shutter] --- [Tombol Catatan Proyek]
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Tombol Thumbnail Buka Preview In-App
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color(0x990F172A))
                        .border(2.dp, Color.White, CircleShape)
                        .clickable {
                            if (lastCapturedFullBitmap != null && lastCapturedUri != null) {
                                showPhotoPreview = true
                            } else {
                                Toast.makeText(context, "Belum ada foto yang diambil", Toast.LENGTH_SHORT).show()
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    val thumb = lastCapturedBitmap
                    if (thumb != null) {
                        Image(
                            bitmap = thumb.asImageBitmap(),
                            contentDescription = "Preview Foto Terakhir",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = "Preview",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                // 2. Tombol Shutter Kamera Utama
                Button(
                    onClick = {
                        if (isCapturing) return@Button
                        isCapturing = true

                        val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
                        val snapLat = latitude
                        val snapLon = longitude
                        val snapAddr = address
                        val snapNote = projectNote

                        imageCapture.takePicture(
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    val processedBitmap = imageProxyToRotatedBitmap(image, isFrontCamera = isFront)
                                    image.close()

                                    coroutineScope.launch(Dispatchers.Default) {
                                        val stampData = LocationStampData(
                                            latitude = snapLat,
                                            longitude = snapLon,
                                            address = snapAddr,
                                            projectNote = snapNote,
                                            mapBitmap = miniMapBitmap
                                        )
                                        val finalPhoto = ImageOverlayHelper.burnWatermarkToPhoto(processedBitmap, stampData)
                                        val savedUri = ImageOverlayHelper.saveBitmapToGallery(context, finalPhoto)

                                        val thumbWidth = 160
                                        val thumbHeight = (finalPhoto.height * (thumbWidth.toFloat() / finalPhoto.width)).toInt()
                                        val thumbBitmap = Bitmap.createScaledBitmap(finalPhoto, thumbWidth, thumbHeight, true)

                                        val shareText = buildString {
                                            if (snapNote.isNotBlank()) append("Catatan: $snapNote\n")
                                            append("Lokasi: $snapAddr\n")
                                            append(String.format(Locale.US, "Koordinat: %.6f, %.6f\n", snapLat, snapLon))
                                            append(String.format(Locale.US, "Maps: https://maps.google.com/?q=%.6f,%.6f", snapLat, snapLon))
                                        }

                                        withContext(Dispatchers.Main) {
                                            isCapturing = false
                                            if (savedUri != null) {
                                                lastCapturedUri = savedUri
                                                lastCapturedBitmap = thumbBitmap
                                                lastCapturedFullBitmap = finalPhoto
                                                lastCapturedCaption = shareText
                                                Toast.makeText(context, "Foto tersimpan! Ketuk thumbnail untuk melihat & share", Toast.LENGTH_SHORT).show()
                                            } else {
                                                Toast.makeText(context, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show()
                                            }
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

                // 3. Tombol Input Catatan Proyek
                IconButton(
                    onClick = { showNoteDialog = true },
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(if (projectNote.isNotBlank()) Color(0xCCFACC15) else Color(0x990F172A))
                        .border(2.dp, Color.White, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.EditNote,
                        contentDescription = "Catatan Proyek",
                        tint = if (projectNote.isNotBlank()) Color(0xFF0F172A) else Color.White,
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }

        // 4. Layar Full-Screen Preview Foto In-App + Tombol Share & Hapus
        val previewBitmap = lastCapturedFullBitmap
        val previewUri = lastCapturedUri
        if (showPhotoPreview && previewBitmap != null && previewUri != null) {
            BackHandler { showPhotoPreview = false }
            InAppPhotoPreviewOverlay(
                bitmap = previewBitmap,
                onClose = { showPhotoPreview = false },
                onShare = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "image/jpeg"
                        putExtra(Intent.EXTRA_STREAM, previewUri)
                        putExtra(Intent.EXTRA_TEXT, lastCapturedCaption)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(shareIntent, "Bagikan Foto GPS via"))
                },
                onDelete = {
                    try {
                        context.contentResolver.delete(previewUri, null, null)
                        lastCapturedUri = null
                        lastCapturedBitmap = null
                        lastCapturedFullBitmap = null
                        showPhotoPreview = false
                        Toast.makeText(context, "Foto dihapus dari galeri", Toast.LENGTH_SHORT).show()
                    } catch (e: Exception) {
                        Toast.makeText(context, "Gagal menghapus foto", Toast.LENGTH_SHORT).show()
                    }
                }
            )
        }
    }
}

@Composable
private fun InAppPhotoPreviewOverlay(
    bitmap: Bitmap,
    onClose: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Gambar Full-Screen dengan Pinch-to-Zoom & Geser
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Hasil Foto GPS",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val newScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = newScale
                        offset = if (newScale > 1f) {
                            Offset(offset.x + pan.x, offset.y + pan.y)
                        } else {
                            Offset.Zero
                        }
                    }
                }
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                )
        )

        // Top Bar: Tombol Kembali & Reset Zoom
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Color(0x99000000))
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0x881E293B))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Tutup Preview",
                    tint = Color.White
                )
            }

            Text(
                text = "Preview Hasil Foto",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp
            )

            // Placeholder penyeimbang posisi tengah
            Spacer(modifier = Modifier.size(42.dp))
        }

        // Bottom Bar: Tombol Hapus & Tombol Bagikan (WhatsApp, dll.)
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xB80F172A))
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = onDelete,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171)),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF87171)),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Hapus",
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Hapus")
            }

            Button(
                onClick = onShare,
                modifier = Modifier.weight(1.4f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF22C55E),
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "Bagikan",
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Bagikan (WA / Lainnya)", fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun imageProxyToRotatedBitmap(image: ImageProxy, isFrontCamera: Boolean): Bitmap {
    val rawBitmap = image.toBitmap()
    val rotation = image.imageInfo.rotationDegrees
    val matrix = Matrix().apply {
        if (rotation != 0) postRotate(rotation.toFloat())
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