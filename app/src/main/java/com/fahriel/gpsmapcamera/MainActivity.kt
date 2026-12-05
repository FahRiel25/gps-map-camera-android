package com.fahriel.gpsmapcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.draw.rotate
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
import coil.compose.AsyncImage
import com.google.android.gms.location.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

private enum class CameraAspectMode(val label: String) {
    FULL("Full"),
    RATIO_16_9("16:9"),
    RATIO_4_3("4:3");

    fun next(): CameraAspectMode = when (this) {
        FULL -> RATIO_16_9
        RATIO_16_9 -> RATIO_4_3
        RATIO_4_3 -> FULL
    }
}

private data class PendingPhotoCapture(
    val rawBitmap: Bitmap,
    val latitude: Double,
    val longitude: Double,
    val headerTitle: String,
    val address: String,
    val plusCode: String,
    val mapBitmap: Bitmap?
)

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

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }.toTypedArray()
    }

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
            permissionLauncher.launch(requiredPermissions)
        }
    }

    if (!hasPermissions) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Button(onClick = { permissionLauncher.launch(requiredPermissions) }) {
                Text("Izinkan Kamera, Lokasi GPS & Galeri")
            }
        }
        return
    }

    // State Lokasi, Plus Code, & Peta Mini
    var latitude by remember { mutableDoubleStateOf(0.0) }
    var longitude by remember { mutableDoubleStateOf(0.0) }
    var headerTitle by remember { mutableStateOf("Mencari wilayah...") }
    var address by remember { mutableStateOf("Mencari sinyal GPS...") }
    var plusCode by remember { mutableStateOf("--------") }
    var miniMapBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isCapturing by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    // State Post-Capture Note & Galeri In-App
    var pendingCapture by remember { mutableStateOf<PendingPhotoCapture?>(null) }
    var stickyProjectNote by remember { mutableStateOf("") }
    var latestGalleryUri by remember { mutableStateOf<Uri?>(null) }
    var showGalleryScreen by remember { mutableStateOf(false) }

    LaunchedEffect(hasPermissions) {
        if (hasPermissions) {
            val existingPhotos = loadGpsCameraPhotos(context)
            latestGalleryUri = existingPhotos.firstOrNull()?.uri
        }
    }

    // State Kontrol Kamera & Sensor Orientasi Fisik
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var flashMode by remember { mutableIntStateOf(ImageCapture.FLASH_MODE_OFF) }
    var aspectMode by remember { mutableStateOf(CameraAspectMode.FULL) }
    var zoomRatio by remember { mutableFloatStateOf(1f) }
    var minZoomRatio by remember { mutableFloatStateOf(1f) }
    var maxZoomRatio by remember { mutableFloatStateOf(4f) }
    var cameraControl by remember { mutableStateOf<CameraControl?>(null) }
    var activeImageCapture by remember { mutableStateOf<ImageCapture?>(null) }

    var targetSurfaceRotation by remember { mutableIntStateOf(Surface.ROTATION_0) }
    var iconRotationDegrees by remember { mutableFloatStateOf(0f) }
    val animatedIconRotation by animateFloatAsState(targetValue = iconRotationDegrees, label = "iconRotation")

    val isDeviceLandscape = targetSurfaceRotation == Surface.ROTATION_90 ||
            targetSurfaceRotation == Surface.ROTATION_270

    DisposableEffect(context) {
        val orientationListener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                when (orientation) {
                    in 45..134 -> {
                        targetSurfaceRotation = Surface.ROTATION_270
                        iconRotationDegrees = -90f
                    }
                    in 135..224 -> {
                        targetSurfaceRotation = Surface.ROTATION_180
                        iconRotationDegrees = 180f
                    }
                    in 225..314 -> {
                        targetSurfaceRotation = Surface.ROTATION_90
                        iconRotationDegrees = 90f
                    }
                    else -> {
                        targetSurfaceRotation = Surface.ROTATION_0
                        iconRotationDegrees = 0f
                    }
                }
            }
        }
        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable()
        }
        onDispose {
            orientationListener.disable()
        }
    }

    LaunchedEffect(targetSurfaceRotation, activeImageCapture) {
        activeImageCapture?.targetRotation = targetSurfaceRotation
    }

    val previewView = remember { PreviewView(context) }

    LaunchedEffect(lensFacing, aspectMode, showGalleryScreen) {
        if (showGalleryScreen) return@LaunchedEffect
        delay(50)

        val cameraProvider = withContext(Dispatchers.IO) {
            ProcessCameraProvider.getInstance(context).get()
        }

        val targetAspect = when (aspectMode) {
            CameraAspectMode.FULL, CameraAspectMode.RATIO_16_9 -> AspectRatio.RATIO_16_9
            CameraAspectMode.RATIO_4_3 -> AspectRatio.RATIO_4_3
        }

        val preview = Preview.Builder()
            .setTargetAspectRatio(targetAspect)
            .build()
            .also {
                it.surfaceProvider = previewView.surfaceProvider
            }

        val imageCapture = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setTargetAspectRatio(targetAspect)
            .setTargetRotation(targetSurfaceRotation)
            .build()
        activeImageCapture = imageCapture

        val cameraSelector = CameraSelector.Builder()
            .requireLensFacing(lensFacing)
            .build()

        try {
            cameraProvider.unbindAll()

            val viewPort = previewView.viewPort
            val camera = if (viewPort != null) {
                val useCaseGroup = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(imageCapture)
                    .setViewPort(viewPort)
                    .build()
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    useCaseGroup
                )
            } else {
                cameraProvider.bindToLifecycle(
                    lifecycleOwner,
                    cameraSelector,
                    preview,
                    imageCapture
                )
            }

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
        activeImageCapture?.flashMode = flashMode
    }

    // Update GPS Real-Time
    DisposableEffect(Unit) {
        val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 2000L)
            .setMinUpdateIntervalMillis(1000L)
            .setMinUpdateDistanceMeters(2f)
            .build()

        fun applyNewLocation(loc: android.location.Location) {
            latitude = loc.latitude
            longitude = loc.longitude

            coroutineScope.launch {
                val details = LocationDetailsHelper.resolveLocationDetails(context, loc.latitude, loc.longitude)
                headerTitle = details.headerTitle
                address = details.fullAddress
                plusCode = details.plusCode

                val mapBmp = OsmMapHelper.fetchMiniMapWithPin(loc.latitude, loc.longitude)
                if (mapBmp != null) miniMapBitmap = mapBmp
            }
        }

        val locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val loc = result.lastLocation ?: return
                applyNewLocation(loc)
            }
        }

        @SuppressLint("MissingPermission")
        fun startUpdates() {
            // 1. Ambil lokasi terakhir dari cache sistem secara instan saat kamera dibuka
            fusedLocationClient.lastLocation.addOnSuccessListener { cachedLoc ->
                if (cachedLoc != null) {
                    applyNewLocation(cachedLoc)
                }
            }
            // 2. Jalankan pelacakan aktif real-time
            fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, Looper.getMainLooper())
        }
        startUpdates()

        onDispose {
            fusedLocationClient.removeLocationUpdates(locationCallback)
        }
    }

    if (showGalleryScreen) {
        GpsGalleryScreen(
            onBackToCamera = { showGalleryScreen = false },
            onPhotosUpdated = { updatedList ->
                latestGalleryUri = updatedList.firstOrNull()?.uri
            }
        )
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(minZoomRatio, maxZoomRatio, pendingCapture) {
                if (pendingCapture == null) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        val updatedZoom = (zoomRatio * zoomChange).coerceIn(minZoomRatio, maxZoomRatio)
                        zoomRatio = updatedZoom
                        cameraControl?.setZoomRatio(updatedZoom)
                    }
                }
            }
    ) {
        // 1. Live CameraX Preview
        val previewModifier = when (aspectMode) {
            CameraAspectMode.FULL -> Modifier.fillMaxSize()
            CameraAspectMode.RATIO_16_9 -> Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(9f / 16f)
            CameraAspectMode.RATIO_4_3 -> Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
        }

        AndroidView(
            modifier = previewModifier,
            factory = { previewView }
        )

        // 2. Bar Kontrol Atas
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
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
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0x880F172A))
                    .rotate(animatedIconRotation)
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

            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0x880F172A))
                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(20.dp))
                    .clickable { aspectMode = aspectMode.next() }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AspectRatio,
                    contentDescription = "Rasio Aspek",
                    tint = Color(0xFFFACC15),
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "${aspectMode.label} • ${if (isDeviceLandscape) "Landscape" else "Portrait"}",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0x880F172A))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
                    .rotate(animatedIconRotation)
            ) {
                Text(
                    text = String.format(Locale.US, "%.1fx", zoomRatio),
                    color = Color.White,
                    fontSize = 12.sp,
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
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0x880F172A))
                    .rotate(animatedIconRotation)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cameraswitch,
                    contentDescription = "Ganti Kamera",
                    tint = Color.White
                )
            }
        }

        // 3. Kontrol Bawah: Preset Zoom, Kartu GPS Overlay (Format Baru), & Baris Shutter
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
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
                            }
                            .rotate(animatedIconRotation),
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

            Spacer(modifier = Modifier.height(10.dp))

            // Kartu Informasi Lokasi Live (Format 5 Baris sesuai Referensi)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xB80F172A))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(92.dp)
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

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = headerTitle,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = address,
                        color = Color(0xFFE2E8F0),
                        fontSize = 10.5.sp,
                        lineHeight = 13.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = String.format(Locale.US, "Lat %.6f° Long %.6f°", latitude, longitude),
                        color = Color(0xFFCBD5E1),
                        fontSize = 10.sp
                    )
                    Text(
                        text = "Plus Code : $plusCode",
                        color = Color(0xFFCBD5E1),
                        fontSize = 10.sp
                    )
                    val timeNow = remember(latitude, longitude) {
                        SimpleDateFormat("dd MMM yyyy • HH:mm 'GMT' XXX", Locale("id", "ID")).apply {
                            timeZone = TimeZone.getTimeZone("Asia/Jakarta")
                        }.format(Date())
                    }
                    Text(
                        text = timeNow,
                        color = Color(0xFF94A3B8),
                        fontSize = 10.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(Color(0x990F172A))
                        .border(2.dp, Color.White, CircleShape)
                        .clickable { showGalleryScreen = true }
                        .rotate(animatedIconRotation),
                    contentAlignment = Alignment.Center
                ) {
                    val thumbUri = latestGalleryUri
                    if (thumbUri != null) {
                        AsyncImage(
                            model = thumbUri,
                            contentDescription = "Galeri Foto GPS",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PhotoLibrary,
                            contentDescription = "Galeri",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }

                Button(
                    onClick = {
                        val capture = activeImageCapture ?: return@Button
                        if (isCapturing || pendingCapture != null) return@Button
                        isCapturing = true

                        capture.targetRotation = targetSurfaceRotation

                        val isFront = lensFacing == CameraSelector.LENS_FACING_FRONT
                        val snapLat = latitude
                        val snapLon = longitude
                        val snapHeader = headerTitle
                        val snapAddr = address
                        val snapPlusCode = plusCode
                        val snapMap = miniMapBitmap

                        capture.takePicture(
                            ContextCompat.getMainExecutor(context),
                            object : ImageCapture.OnImageCapturedCallback() {
                                override fun onCaptureSuccess(image: ImageProxy) {
                                    val processedBitmap = imageProxyToRotatedBitmap(image, isFrontCamera = isFront)
                                    image.close()

                                    isCapturing = false
                                    pendingCapture = PendingPhotoCapture(
                                        rawBitmap = processedBitmap,
                                        latitude = snapLat,
                                        longitude = snapLon,
                                        headerTitle = snapHeader,
                                        address = snapAddr,
                                        plusCode = snapPlusCode,
                                        mapBitmap = snapMap
                                    )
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

                Spacer(modifier = Modifier.size(52.dp))
            }
        }

        // 4. Layar Konfirmasi & Input Catatan Proyek Pasca-Pengambilan Gambar
        val activePending = pendingCapture
        if (activePending != null) {
            BackHandler(enabled = !isSaving) {
                pendingCapture = null
            }

            PostCaptureNoteOverlay(
                pending = activePending,
                initialNote = stickyProjectNote,
                isSaving = isSaving,
                onRetake = {
                    if (!isSaving) pendingCapture = null
                },
                onConfirmSave = { finalNote, keepNoteForNext ->
                    if (isSaving) return@PostCaptureNoteOverlay
                    isSaving = true
                    stickyProjectNote = if (keepNoteForNext) finalNote else ""

                    coroutineScope.launch(Dispatchers.Default) {
                        val captureTimestamp = System.currentTimeMillis()
                        val stampData = LocationStampData(
                            latitude = activePending.latitude,
                            longitude = activePending.longitude,
                            headerTitle = activePending.headerTitle,
                            address = activePending.address,
                            plusCode = activePending.plusCode,
                            projectNote = finalNote,
                            timestampMillis = captureTimestamp,
                            mapBitmap = activePending.mapBitmap
                        )
                        val watermarkedPhoto = ImageOverlayHelper.burnWatermarkToPhoto(
                            activePending.rawBitmap,
                            stampData
                        )
                        val savedUri = ImageOverlayHelper.saveBitmapToGallery(
                            context = context,
                            bitmap = watermarkedPhoto,
                            latitude = activePending.latitude,
                            longitude = activePending.longitude,
                            timestampMillis = captureTimestamp
                        )

                        withContext(Dispatchers.Main) {
                            isSaving = false
                            pendingCapture = null
                            if (savedUri != null) {
                                latestGalleryUri = savedUri
                                Toast.makeText(context, "Foto & EXIF GPS tersimpan!", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "Gagal menyimpan foto", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun PostCaptureNoteOverlay(
    pending: PendingPhotoCapture,
    initialNote: String,
    isSaving: Boolean,
    onRetake: () -> Unit,
    onConfirmSave: (note: String, keepForNext: Boolean) -> Unit
) {
    var noteInput by remember { mutableStateOf(initialNote) }
    var keepForNext by remember { mutableStateOf(initialNote.isNotEmpty()) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF090D16))
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onRetake,
                    enabled = !isSaving,
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFF87171))
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Foto Ulang", fontWeight = FontWeight.SemiBold)
                }

                Text(
                    text = "Detail Dokumentasi",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )

                Spacer(modifier = Modifier.width(88.dp))
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = pending.rawBitmap.asImageBitmap(),
                    contentDescription = "Hasil Jepretan",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFF0F172A))
                    .padding(16.dp)
            ) {
                Text(
                    text = "Catatan Proyek / Keterangan (Opsional)",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    placeholder = {
                        Text(
                            "Kosongkan jika tanpa catatan, atau tulis keterangan...",
                            color = Color(0xFF64748B),
                            fontSize = 13.sp
                        )
                    },
                    singleLine = false,
                    maxLines = 2,
                    enabled = !isSaving,
                    trailingIcon = {
                        if (noteInput.isNotEmpty() && !isSaving) {
                            IconButton(onClick = { noteInput = "" }) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "Hapus teks",
                                    tint = Color(0xFF94A3B8)
                                )
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFFFACC15),
                        unfocusedBorderColor = Color(0xFF334155),
                        cursorColor = Color(0xFFFACC15)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )

                if (noteInput.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .clickable(enabled = !isSaving) { keepForNext = !keepForNext },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = keepForNext,
                            onCheckedChange = { keepForNext = it },
                            enabled = !isSaving,
                            colors = CheckboxDefaults.colors(
                                checkedColor = Color(0xFFFACC15),
                                checkmarkColor = Color(0xFF0F172A)
                            )
                        )
                        Text(
                            text = "Gunakan catatan ini untuk foto berikutnya",
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(12.dp))
                }

                Button(
                    onClick = { onConfirmSave(noteInput.trim(), keepForNext) },
                    enabled = !isSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF22C55E),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            color = Color.White,
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Menyimpan Watermark...", fontWeight = FontWeight.Bold)
                    } else {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (noteInput.isBlank()) "Simpan Tanpa Catatan" else "Simpan dengan Catatan",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

private fun imageProxyToRotatedBitmap(image: ImageProxy, isFrontCamera: Boolean): Bitmap {
    val rawBitmap = image.toBitmap()
    val rotation = image.imageInfo.rotationDegrees
    val cropRect = image.cropRect

    val croppedBitmap = if (
        cropRect.width() > 0 && cropRect.height() > 0 &&
        (cropRect.width() < rawBitmap.width || cropRect.height() < rawBitmap.height)
    ) {
        Bitmap.createBitmap(
            rawBitmap,
            cropRect.left.coerceAtLeast(0),
            cropRect.top.coerceAtLeast(0),
            cropRect.width().coerceAtMost(rawBitmap.width - cropRect.left),
            cropRect.height().coerceAtMost(rawBitmap.height - cropRect.top)
        )
    } else {
        rawBitmap
    }

    val matrix = Matrix().apply {
        if (rotation != 0) postRotate(rotation.toFloat())
        if (isFrontCamera) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(croppedBitmap, 0, 0, croppedBitmap.width, croppedBitmap.height, matrix, true)
}