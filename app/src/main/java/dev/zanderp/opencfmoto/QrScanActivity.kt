package dev.zanderp.opencfmoto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import android.widget.Button
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class QrScanActivity : AppCompatActivity() {
    companion object {
        const val RESULT_QR = "qr_url"
        /** Group rides reuse this scanner: no manual bike Wi-Fi entry, and a hint about the group's QR. */
        const val EXTRA_HIDE_MANUAL = "hide_manual"
        const val EXTRA_HINT_RES = "hint_res"
    }

    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val scanner = BarcodeScanning.getClient(
        com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )
    private val handled = AtomicBoolean(false)
    private var camera: Camera? = null

    private val photoPicker = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) decodePhoto(uri)
    }

    private val cameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else {
            Toast.makeText(this, getString(R.string.dep_perms_detail, getString(R.string.dep_perm_camera)), Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_qr_scan)
        // Edge-to-edge: the bottom buttons (and the zoom bar above them) must clear the navigation bar.
        val bar = findViewById<View>(R.id.qr_bottom_bar)
        val zoomBar = findViewById<View>(R.id.qr_zoom_bar)
        val barPad = intArrayOf(bar.paddingLeft, bar.paddingTop, bar.paddingRight, bar.paddingBottom)
        val zoomMargin = (zoomBar.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.qr_root)) { _, insets ->
            val b = insets.getInsets(SafeInsets.BARS)
            bar.setPadding(barPad[0] + b.left, barPad[1], barPad[2] + b.right, barPad[3] + b.bottom)
            (zoomBar.layoutParams as android.widget.FrameLayout.LayoutParams).bottomMargin = zoomMargin + b.bottom
            zoomBar.requestLayout()
            insets
        }
        if (intent.getBooleanExtra(EXTRA_HIDE_MANUAL, false)) findViewById<Button>(R.id.btn_manual_wifi).visibility = View.GONE
        intent.getIntExtra(EXTRA_HINT_RES, 0).takeIf { it != 0 }?.let { findViewById<TextView>(R.id.hint).setText(it) }
        findViewById<Button>(R.id.btn_qr_photo).setOnClickListener {
            photoPicker.launch("image/*")
        }
        findViewById<Button>(R.id.btn_manual_wifi).setOnClickListener {
            ManualWifiPairing.show(this) { raw, _ ->
                if (!handled.compareAndSet(false, true)) return@show
                setResult(RESULT_OK, Intent().putExtra(RESULT_QR, raw))
                finish()
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            startCamera()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        analyzerExecutor.shutdown()
        scanner.close()
        super.onDestroy()
    }

    private fun startCamera() {
        val previewView = findViewById<PreviewView>(R.id.preview_view)
        // Catch Throwable: on ROMs that fake their API level CameraX throws NoSuchMethodError (an Error).
        val providerFuture = try { ProcessCameraProvider.getInstance(this) } catch (e: Throwable) {
            cameraFailed(e); return
        }
        providerFuture.addListener({
            val provider = try { providerFuture.get() } catch (e: Throwable) { cameraFailed(e); return@addListener }
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            // The dash's pairing QR carries a whole URL (over 160 characters): at the default 640x480 its modules are
            // two or three pixels wide and it never reads. Full HD does.
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(android.util.Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER),
                    ).build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analyzerExecutor) { proxy -> analyze(proxy) }
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis,
                )
                setupZoomButtons()
            } catch (e: Throwable) {
                cameraFailed(e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** Camera unusable on this phone: say so and leave the "pick a photo of the QR" path available. */
    private fun cameraFailed(e: Throwable) {
        LogBus.log("[QR] camera start failed: $e")
        findViewById<TextView>(R.id.hint).text = getString(R.string.qr_camera_failed)
    }

    private fun setupZoomButtons() {
        findViewById<Button>(R.id.btn_zoom_1x).setOnClickListener { setZoom(1f) }
        findViewById<Button>(R.id.btn_zoom_2x).setOnClickListener { setZoom(2f) }
        findViewById<Button>(R.id.btn_zoom_3x).setOnClickListener { setZoom(3f) }
    }

    private fun setZoom(ratio: Float) {
        val cam = camera ?: return
        val state = cam.cameraInfo.zoomState.value ?: return
        val clamped = ratio.coerceIn(state.minZoomRatio, state.maxZoomRatio)
        cam.cameraControl.setZoomRatio(clamped)
    }

    private fun decodePhoto(uri: Uri) {
        if (!handled.compareAndSet(false, true)) return
        try {
            val image = InputImage.fromFilePath(this, uri)
            scanner.process(image)
                .addOnSuccessListener { barcodes ->
                    val qr = barcodes.firstOrNull { it.format == Barcode.FORMAT_QR_CODE }?.rawValue
                    if (qr != null) {
                        setResult(RESULT_OK, Intent().putExtra(RESULT_QR, qr))
                        finish()
                    } else {
                        handled.set(false)
                        Toast.makeText(this, getString(R.string.main_invalid_qr), Toast.LENGTH_LONG).show()
                    }
                }
                .addOnFailureListener {
                    handled.set(false)
                    LogBus.log("[QR] photo not read: ${it.message}")
                    Toast.makeText(this, R.string.qr_photo_failed, Toast.LENGTH_LONG).show()
                }
        } catch (e: Exception) {
            handled.set(false)
            LogBus.log("[QR] photo not read: ${e.message}")
            Toast.makeText(this, R.string.qr_photo_failed, Toast.LENGTH_LONG).show()
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyze(proxy: ImageProxy) {
        if (handled.get()) {
            proxy.close()
            return
        }
        val media = proxy.image
        if (media == null) {
            proxy.close()
            return
        }
        val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        scanner.process(image)
            .addOnSuccessListener { barcodes ->
                val qr = barcodes.firstOrNull { it.format == Barcode.FORMAT_QR_CODE }?.rawValue
                if (qr != null && handled.compareAndSet(false, true)) {
                    setResult(RESULT_OK, Intent().putExtra(RESULT_QR, qr))
                    finish()
                }
            }
            .addOnCompleteListener { proxy.close() }
    }
}
