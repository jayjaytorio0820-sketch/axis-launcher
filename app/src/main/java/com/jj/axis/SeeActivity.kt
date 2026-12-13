package com.jj.axis

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** "See the world": Axis's own camera. Ask what it sees and it explains. */
class SeeActivity : ComponentActivity() {

    companion object {
        @Volatile var current: SeeActivity? = null
            private set
    }

    private lateinit var preview: PreviewView
    private lateinit var answer: TextView
    private lateinit var status: TextView
    private var capture: ImageCapture? = null
    private var back = true
    private val scope = MainScope()
    private val d by lazy { resources.displayMetrics.density }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))

        // top: title + status
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18 * d).toInt(), (40 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }
        top.addView(TextView(this).apply { text = "👁  See the world"; setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.create("sans-serif-light", Typeface.NORMAL) })
        status = TextView(this).apply { setTextColor(0xFF9FB4D9.toInt()); textSize = 13f; text = "Itanong: \"Ano ang nakikita mo?\"" }
        top.addView(status)
        root.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        // bottom: answer card + controls
        val bottom = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((12 * d).toInt(), 0, (12 * d).toInt(), (30 * d).toInt()) }
        answer = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 15f; setLineSpacing(0f, 1.2f)
            setPadding((16 * d).toInt(), (12 * d).toInt(), (16 * d).toInt(), (12 * d).toInt())
        }
        val answerBox = ScrollView(this).apply {
            background = GradientDrawable().apply { cornerRadius = 20 * d; setColor(0xD90A0F1C.toInt()); setStroke((1 * d).toInt(), 0x885AB0FF.toInt()) }
            addView(answer); visibility = android.view.View.GONE
        }
        bottom.addView(answerBox, LinearLayout.LayoutParams(-1, (170 * d).toInt()).apply { bottomMargin = (10 * d).toInt() })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val input = EditText(this).apply {
            hint = "Itanong sa nakikita…"; setTextColor(Color.WHITE); setHintTextColor(0xFF8090A8.toInt()); textSize = 14f
            background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(0x99101624.toInt()) }
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
        }
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(btn("Ask") { val q = input.text.toString().trim().ifEmpty { "Ano ang nakikita mo?" }; input.setText(""); scope.launch { showAsk(q, answerBox) } })
        row.addView(btn("⟲") { back = !back; startCamera() })
        bottom.addView(row)

        // big hold-to-talk button
        val mic = TextView(this).apply {
            text = "🎙  I-hold para magtanong"; setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply { cornerRadius = 28 * d; colors = intArrayOf(0xFF2B6CE0.toInt(), 0xFF5AB0FF.toInt()); orientation = GradientDrawable.Orientation.LEFT_RIGHT }
        }
        mic.setOnTouchListener { v, e ->
            val svc = AxisAccessibilityService.instance
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.alpha = 0.7f; if (svc == null) status.text = "I-on muna ang Axis Agent sa Accessibility" else svc.startPtt() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; svc?.endPtt() }
            }
            true
        }
        bottom.addView(mic, LinearLayout.LayoutParams(-1, (56 * d).toInt()).apply { topMargin = (10 * d).toInt() })
        root.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else requestPermissions(arrayOf(Manifest.permission.CAMERA), 21)
    }

    private fun btn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
        background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(0x993B5BA0.toInt()) }
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginStart = (8 * d).toInt() }
        setOnClickListener { onClick() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera() else status.text = "Kailangan ng camera permission."
    }

    override fun onResume() { super.onResume(); current = this }
    override fun onPause() { if (current === this) current = null; super.onPause() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val cap = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setJpegQuality(80).build()
            capture = cap
            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA, pv, cap)
            } catch (e: Exception) { status.text = "Camera error: ${e.message}" }
        }, androidx.core.content.ContextCompat.getMainExecutor(this))
    }

    /** Takes a photo (small JPEG) of what the camera sees right now. */
    private suspend fun snap(): ByteArray = suspendCancellableCoroutine { cont ->
        val cap = capture ?: run { cont.resumeWithException(Exception("Hindi pa handa ang camera")); return@suspendCancellableCoroutine }
        cap.takePicture(androidx.core.content.ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                try {
                    val buf = image.planes[0].buffer
                    val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                    val rot = image.imageInfo.rotationDegrees
                    image.close()
                    cont.resume(shrink(bytes, rot))
                } catch (e: Exception) { image.close(); cont.resumeWithException(e) }
            }
            override fun onError(exception: ImageCaptureException) { cont.resumeWithException(exception) }
        })
    }

    private fun shrink(jpeg: ByteArray, rotation: Int): ByteArray {
        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
        var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: return jpeg
        val maxSide = 1024f
        val scale = minOf(1f, maxSide / maxOf(bmp.width, bmp.height))
        val m = Matrix().apply { postRotate(rotation.toFloat()); postScale(scale, scale) }
        bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        return ByteArrayOutputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 75, it); it.toByteArray() }
    }

    /** Ask about what the camera sees. Used by the Ask button and by voice commands. */
    suspend fun ask(question: String): String {
        status.text = "📸 Tumitingin… \"$question\""
        val prefs = Prefs(this)
        return try {
            val img = snap()
            status.text = "🧠 Nag-iisip…"
            val r = withContext(Dispatchers.IO) {
                Gemini(prefs.apiKey, prefs.model) { m -> prefs.model = m }.askJson(
                    "Ikaw si Axis. Ito ang nakikita mo ngayon sa camera ng phone ni ${prefs.userName}. " +
                        "Sagutin ang tanong tungkol sa larawan nang malinaw, sa Taglish, hanggang 5 pangungusap. " +
                        "Kung may text, basahin. Kung hindi sigurado, sabihin. Sumagot ng JSON: {\"say\":\"...\"}",
                    "TANONG: $question", maxTokens = 700, imageJpeg = img
                )
            }
            val say = r.optString("say").ifBlank { "Hindi ko masabi kung ano ito." }
            answer.text = "❓ $question\n\n$say"
            (answer.parent as? android.view.View)?.visibility = android.view.View.VISIBLE
            status.text = "Itanong ulit, o itutok sa iba."
            say
        } catch (e: Exception) {
            status.text = "❌ ${e.message}"
            "Hindi ko nakita nang maayos: ${e.message}"
        }
    }

    private suspend fun showAsk(q: String, box: android.view.View) {
        val say = ask(q)
        box.visibility = android.view.View.VISIBLE
        AxisAccessibilityService.instance?.speak(say)
    }
}
