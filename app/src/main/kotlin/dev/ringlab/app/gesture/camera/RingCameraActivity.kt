package dev.ringlab.app.gesture.camera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import dev.ringlab.app.R
import dev.ringlab.app.design.RingLabTheme
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.PrimaryButton
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The RingLab camera (gesture action `camera.ringlab`):
 * a CameraX preview with an "armed" banner; each ring tap (or the button)
 * takes a picture into `Pictures/RingLab` and flashes the screen. Launched
 * with [EXTRA_SHOOT] it takes one picture as soon as the preview runs.
 */
class RingCameraActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SHOOT = "dev.ringlab.app.extra.SHOOT"
        private const val SHOOT_SETTLE_MS = 600L

        @Volatile
        private var resumedRef: WeakReference<RingCameraActivity>? = null

        /** The activity while it is resumed, else null. */
        val resumed: RingCameraActivity? get() = resumedRef?.get()

        fun intent(context: Context, shoot: Boolean): Intent =
            Intent(context, RingCameraActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_SHOOT, shoot)
    }

    private var imageCapture: ImageCapture? = null
    private var shootWhenReady = false
    private var flashTick by mutableIntStateOf(0)
    private var status by mutableStateOf<String?>(null)
    private var permitted by mutableStateOf(false)
    private var shots by mutableIntStateOf(0)

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        permitted = ok
        if (!ok) status = getString(R.string.gestures_camera_no_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shootWhenReady = intent?.getBooleanExtra(EXTRA_SHOOT, false) == true
        permitted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!permitted) permissionLauncher.launch(Manifest.permission.CAMERA)
        // The preview is black in both themes: the status-bar icons stay light.
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = false
        setContent {
            // v0.7: the app's design system (dark set: everything here stands on the camera picture). UI only.
            RingLabTheme(dark = true) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    if (permitted) {
                        AndroidView(
                            factory = { ctx -> PreviewView(ctx).also { bindCamera(it) } },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    val alpha by animateFloatAsState(
                        targetValue = if (flashTick % 2 == 1) 0.85f else 0f,
                        animationSpec = tween(durationMillis = 120),
                        finishedListener = { if (flashTick % 2 == 1) flashTick++ },
                        label = "flash",
                    )
                    Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = alpha)))
                    Column(
                        Modifier.fillMaxWidth().safeDrawingPadding().padding(12.dp).align(Alignment.TopCenter),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            stringResource(R.string.gestures_camera_banner),
                            style = RlType.bodyStrong,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .background(Color(0x99000000), RoundedCornerShape(RlDimens.smallCardRadius))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                        val s = status
                        if (s != null) {
                            Text(s, style = RlType.secondary, color = Color.White, modifier = Modifier.padding(top = 6.dp))
                        } else if (shots > 0) {
                            Text("Photos: $shots", style = RlType.monoMeta, color = Color.White, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                    PrimaryButton(
                        stringResource(R.string.gestures_camera_shutter),
                        onClick = { shoot() },
                        modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp),
                        height = RlDimens.buttonLarge,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_SHOOT, false)) {
            if (!shoot()) shootWhenReady = true
        }
    }

    override fun onResume() {
        super.onResume()
        resumedRef = WeakReference(this)
    }

    override fun onPause() {
        if (resumedRef?.get() === this) resumedRef = null
        super.onPause()
    }

    private fun bindCamera(view: PreviewView) {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(view.surfaceProvider) }
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                imageCapture = capture
                if (shootWhenReady) {
                    view.postDelayed({
                        if (shootWhenReady) {
                            shootWhenReady = false
                            shoot()
                        }
                    }, SHOOT_SETTLE_MS)
                }
            } catch (e: Exception) {
                status = "Camera error: ${e.javaClass.simpleName}"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Takes one picture. False when the camera is not bound yet. Main thread. */
    fun shoot(): Boolean {
        val capture = imageCapture ?: return false
        val name = "RingLab_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/RingLab")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            values,
        ).build()
        flashTick = if (flashTick % 2 == 0) flashTick + 1 else flashTick + 2
        capture.takePicture(
            options,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    shots++
                    status = null
                }

                override fun onError(exception: ImageCaptureException) {
                    status = "Photo failed: ${exception.imageCaptureError}"
                }
            },
        )
        return true
    }
}
