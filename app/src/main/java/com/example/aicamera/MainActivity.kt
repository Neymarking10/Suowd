package com.example.aicamera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.mlkit.vision.MlKitAnalyzer
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.mlkit.vision.objects.ObjectDetection
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions
import kotlinx.coroutines.delay
import kotlin.math.abs

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                AICameraApp()
            }
        }
    }
}

@Composable
fun AICameraApp() {
    val context = LocalContext.current
    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { granted -> hasCameraPermission = granted }
    )

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            launcher.launch(Manifest.permission.CAMERA)
        }
    }

    if (hasCameraPermission) {
        CameraScreen()
    } else {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Camera permission is required to run AI Camera.")
        }
    }
}

@Composable
fun CameraScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var guidanceText by remember { mutableStateOf("Point camera at your subject") }
    var isAligned by remember { mutableStateOf(false) }
    var aiSuggestedFilter by remember { mutableStateOf("NATURAL") }
    var selectedFilterMode by remember { mutableStateOf("AUTO") } // AUTO or manual filter name
    var subjectBox by remember { mutableStateOf<RectF?>(null) }
    var autoShutterEnabled by remember { mutableStateOf(true) }
    var countdown by remember { mutableIntStateOf(0) }
    var flashEffect by remember { mutableStateOf(false) }
    var isFrontCamera by remember { mutableStateOf(false) }

    // In-App Photo Viewer & Editor states
    var lastRawBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var lastEditedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var previewFilter by remember { mutableStateOf("NATURAL") }
    var showPreviewViewer by remember { mutableStateOf(false) }

    val effectiveFilter = if (selectedFilterMode == "AUTO") aiSuggestedFilter else selectedFilterMode

    val cameraController = remember {
        LifecycleCameraController(context).apply {
            bindToLifecycle(lifecycleOwner)
        }
    }

    // Handle photo capture and update in-app preview thumbnail + save to gallery
    fun triggerCapture() {
        capturePhoto(context, cameraController, effectiveFilter, isFrontCamera) { raw, edited ->
            lastRawBitmap = raw
            lastEditedBitmap = edited
            previewFilter = effectiveFilter
        }
    }

    LaunchedEffect(isAligned, autoShutterEnabled, showPreviewViewer) {
        if (isAligned && autoShutterEnabled && !showPreviewViewer) {
            for (i in 3 downTo 1) {
                countdown = i
                delay(500L)
            }
            countdown = 0
            flashEffect = true
            triggerCapture()
            delay(150L)
            flashEffect = false
            delay(2000L)
        } else {
            countdown = 0
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        val screenWidth = constraints.maxWidth.toFloat()
        val screenHeight = constraints.maxHeight.toFloat()

        LaunchedEffect(screenWidth, screenHeight) {
            setupAIAnalyzer(
                context = context,
                controller = cameraController,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                onUpdate = { text, aligned, box, filter ->
                    guidanceText = text
                    isAligned = aligned
                    subjectBox = box
                    aiSuggestedFilter = filter
                }
            )
        }

        // 1. Live Camera Preview
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    controller = cameraController
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // 2. Aiming Target & Subject Tracking Overlay
        Canvas(modifier = Modifier.fillMaxSize()) {
            val targetX = size.width * 0.66f
            val targetY = size.height * 0.48f
            val ringColor = if (isAligned) Color(0xFF4CAF50) else Color.White

            drawCircle(
                color = ringColor,
                radius = 45f,
                center = Offset(targetX, targetY),
                style = Stroke(width = 6f)
            )

            subjectBox?.let { box ->
                drawRect(
                    color = ringColor.copy(alpha = 0.7f),
                    topLeft = Offset(box.left, box.top),
                    size = Size(box.width(), box.height()),
                    style = Stroke(width = 4f)
                )
                drawLine(
                    color = ringColor,
                    start = Offset(box.centerX(), box.centerY()),
                    end = Offset(targetX, targetY),
                    strokeWidth = 4f
                )
            }
        }

        // 3. Top HUD (Active Effect & Aiming Cue)
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 44.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                color = Color.Black.copy(alpha = 0.65f),
                shape = RoundedCornerShape(20.dp)
            ) {
                val label = if (selectedFilterMode == "AUTO") {
                    "AI Auto-Effect: $aiSuggestedFilter"
                } else {
                    "Manual Effect: $selectedFilterMode"
                }
                Text(
                    text = label,
                    color = Color(0xFFFFD60A),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                color = if (isAligned) Color(0xFF1B5E20) else Color.Black.copy(alpha = 0.75f),
                shape = RoundedCornerShape(24.dp)
            ) {
                Text(
                    text = if (countdown > 0) "Snapping in $countdown..." else guidanceText,
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
        }

        // 4. Bottom Controls: Effect Selector Strip + Thumbnail + Shutter + Flip Cam
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(top = 10.dp, bottom = 34.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Scrollable Effect Selector Bar
            val filterOptions = listOf(
                "AUTO", "NATURAL", "WARM FOOD", "SOFT PORTRAIT",
                "VIVID LANDSCAPE", "B&W NOIR", "VINTAGE FILM", "COOL CYBER"
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filterOptions.forEach { mode ->
                    val isSelected = selectedFilterMode == mode
                    Surface(
                        color = if (isSelected) Color(0xFFD96B38) else Color.DarkGray.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.clickable { selectedFilterMode = mode }
                    ) {
                        Text(
                            text = mode,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            // Main Action Row: Last Photo Thumbnail | Auto-Snap | Shutter | Flip Cam
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // In-App Thumbnail Preview Button (Opens photo right inside the app)
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.DarkGray)
                        .border(2.dp, Color.White, RoundedCornerShape(12.dp))
                        .clickable(enabled = lastEditedBitmap != null) {
                            showPreviewViewer = true
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (lastEditedBitmap != null) {
                        Image(
                            bitmap = lastEditedBitmap!!.asImageBitmap(),
                            contentDescription = "Last Photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("PIC", color = Color.LightGray, fontSize = 11.sp)
                    }
                }

                // Auto-Snap Toggle
                FilterChip(
                    selected = autoShutterEnabled,
                    onClick = { autoShutterEnabled = !autoShutterEnabled },
                    label = { Text(if (autoShutterEnabled) "Auto: ON" else "Auto: OFF", fontSize = 12.sp) }
                )

                // Manual Shutter Button
                Button(
                    onClick = { triggerCapture() },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White),
                    modifier = Modifier.size(70.dp)
                ) {}

                // Flip Front/Back Camera Button
                OutlinedButton(
                    onClick = {
                        isFrontCamera = !isFrontCamera
                        cameraController.cameraSelector = if (isFrontCamera) {
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        } else {
                            CameraSelector.DEFAULT_BACK_CAMERA
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Flip", color = Color.White, fontSize = 12.sp)
                }
            }
        }

        // White Flash Effect
        if (flashEffect) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.White.copy(alpha = 0.8f))
            )
        }

        // 5. FULL-SCREEN IN-APP PHOTO VIEWER & EFFECT EDITOR
        if (showPreviewViewer && lastRawBitmap != null && lastEditedBitmap != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                Image(
                    bitmap = lastEditedBitmap!!.asImageBitmap(),
                    contentDescription = "Captured Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 140.dp, top = 60.dp)
                )

                // Top Bar: Back to Camera & Save New Version
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(top = 40.dp, start = 16.dp, end = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = { showPreviewViewer = false },
                        colors = ButtonDefaults.buttonColors(containerColor = Color.DarkGray)
                    ) {
                        Text("← Camera", color = Color.White)
                    }

                    Button(
                        onClick = {
                            saveBitmapToGallery(context, lastEditedBitmap!!, previewFilter)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD96B38))
                    ) {
                        Text("Save Edit", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }

                // Bottom Effect Switcher for the Captured Photo
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color(0xFF141414))
                        .padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Tap an effect to restyle photo ($previewFilter)",
                        color = Color.LightGray,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    val editEffects = listOf(
                        "NATURAL", "WARM FOOD", "SOFT PORTRAIT",
                        "VIVID LANDSCAPE", "B&W NOIR", "VINTAGE FILM", "COOL CYBER"
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        editEffects.forEach { fx ->
                            val active = previewFilter == fx
                            Surface(
                                color = if (active) Color(0xFFD96B38) else Color.DarkGray,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.clickable {
                                    previewFilter = fx
                                    lastEditedBitmap = applyColorFilter(lastRawBitmap!!, fx)
                                }
                            ) {
                                Text(
                                    text = fx,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun setupAIAnalyzer(
    context: Context,
    controller: LifecycleCameraController,
    screenWidth: Float,
    screenHeight: Float,
    onUpdate: (String, Boolean, RectF?, String) -> Unit
) {
    val objectDetector = ObjectDetection.getClient(
        ObjectDetectorOptions.Builder()
            .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
            .build()
    )

    val sceneLabeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder()
            .setConfidenceThreshold(0.70f)
            .build()
    )

    val executor = ContextCompat.getMainExecutor(context)

    val analyzer = MlKitAnalyzer(
        listOf(objectDetector, sceneLabeler),
        ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED,
        executor
    ) { result ->
        val labels = result.getValue(sceneLabeler)?.map { it.text.lowercase() }.orEmpty()
        val filter = when {
            labels.any { it in listOf("food", "dish", "cuisine", "drink", "meal") } -> "WARM FOOD"
            labels.any { it in listOf("person", "smile", "selfie", "face", "portrait") } -> "SOFT PORTRAIT"
            labels.any { it in listOf("sky", "mountain", "nature", "beach", "plant") } -> "VIVID LANDSCAPE"
            else -> "NATURAL"
        }

        val mainSubject = result.getValue(objectDetector)?.firstOrNull()
        if (mainSubject == null) {
            onUpdate("Point camera at a subject", false, null, filter)
        } else {
            val box = RectF(mainSubject.boundingBox)
            val idealX = screenWidth * 0.66f
            val idealY = screenHeight * 0.48f
            val tolerance = screenWidth * 0.09f

            val diffX = box.centerX() - idealX
            val diffY = box.centerY() - idealY

            val (hint, aligned) = when {
                abs(diffX) < tolerance && abs(diffY) < tolerance -> "Perfect Aim! Hold still" to true
                diffX > tolerance -> "Move camera right ➔" to false
                diffX < -tolerance -> "⬅ Move camera left" to false
                diffY > tolerance -> "Tilt camera down ⬇" to false
                else -> "Tilt camera up ⬆" to false
            }
            onUpdate(hint, aligned, box, filter)
        }
    }

    controller.setImageAnalysisAnalyzer(executor, analyzer)
}

private fun capturePhoto(
    context: Context,
    controller: LifecycleCameraController,
    filterType: String,
    mirrorHorizontal: Boolean,
    onCaptured: (raw: Bitmap, edited: Bitmap) -> Unit
) {
    val executor = ContextCompat.getMainExecutor(context)

    controller.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) {
            val rawBitmap = image.toBitmap()
            val orientedBitmap = transformBitmap(
                rawBitmap,
                image.imageInfo.rotationDegrees.toFloat(),
                mirrorHorizontal
            )
            val finalBitmap = applyColorFilter(orientedBitmap, filterType)
            saveBitmapToGallery(context, finalBitmap, filterType)
            onCaptured(orientedBitmap, finalBitmap)
            image.close()
        }

        override fun onError(exception: ImageCaptureException) {
            Toast.makeText(context, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
        }
    })
}

private fun applyColorFilter(source: Bitmap, filterType: String): Bitmap {
    val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(result)
    val paint = Paint()
    val matrix = ColorMatrix()

    when (filterType) {
        "WARM FOOD" -> {
            matrix.setSaturation(1.35f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.12f, 0f, 0f, 0f, 10f,
                        0f, 1.05f, 0f, 0f, 5f,
                        0f, 0f, 0.90f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "VIVID LANDSCAPE" -> {
            matrix.setSaturation(1.4f)
            val contrast = 1.15f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "SOFT PORTRAIT" -> {
            matrix.set(
                floatArrayOf(
                    1.05f, 0f, 0f, 0f, 12f,
                    0f, 1.03f, 0f, 0f, 10f,
                    0f, 0f, 1.02f, 0f, 8f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        }
        "B&W NOIR" -> {
            matrix.setSaturation(0f)
            val contrast = 1.25f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        contrast, 0f, 0f, 0f, translate,
                        0f, contrast, 0f, 0f, translate,
                        0f, 0f, contrast, 0f, translate,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "VINTAGE FILM" -> {
            matrix.setSaturation(0.85f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1.10f, 0.08f, 0f, 0f, 14f,
                        0.04f, 1.02f, 0f, 0f, 8f,
                        0f, 0f, 0.82f, 0f, 12f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        "COOL CYBER" -> {
            matrix.setSaturation(1.25f)
            matrix.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        0.92f, 0f, 0.05f, 0f, 0f,
                        0f, 1.04f, 0.05f, 0f, 4f,
                        0.05f, 0.08f, 1.20f, 0f, 14f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        else -> { }
    }

    paint.colorFilter = ColorMatrixColorFilter(matrix)
    canvas.drawBitmap(source, 0f, 0f, paint)
    return result
}

private fun transformBitmap(bitmap: Bitmap, degrees: Float, mirror: Boolean): Bitmap {
    val matrix = Matrix()
    if (degrees != 0f) matrix.postRotate(degrees)
    if (mirror) matrix.postScale(-1f, 1f)
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}

private fun saveBitmapToGallery(context: Context, bitmap: Bitmap, filterName: String) {
    val cleanFilter = filterName.replace(" ", "_").replace("&", "AND")
    val filename = "AI_Cam_${cleanFilter}_${System.currentTimeMillis()}.jpg"
    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
        put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/AICamera")
    }

    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
    uri?.let {
        context.contentResolver.openOutputStream(it)?.use { stream ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 95, stream)
        }
        Toast.makeText(context, "Saved ($filterName)!", Toast.LENGTH_SHORT).show()
    }
}
