package com.jj.axis

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class AxisAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: AxisAccessibilityService? = null
            private set
        /** Lets the launcher show what the agent is doing. */
        var statusListener: ((String) -> Unit)? = null
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    lateinit var overlay: AgentOverlay
        private set
    lateinit var prefs: Prefs
        private set
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var agentJob: Job? = null
    var listening = false
        private set

    val isRunning: Boolean get() = agentJob?.isActive == true

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = Prefs(this)
        overlay = AgentOverlay(this) { onBubbleTap() }
        if (AppRepo.apps.isEmpty()) AppRepo.load(this)
        if (prefs.showBubble) overlay.showBubble()
        tts = TextToSpeech(this) { st -> ttsReady = st == TextToSpeech.SUCCESS }
        toast("Axis agent: handa na")
    }

    @Volatile private var lastEventAt = 0L

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // ignore our own overlay windows
        if (event?.packageName?.toString() == packageName) return
        lastEventAt = android.os.SystemClock.uptimeMillis()
    }

    /** Wait until the screen has been quiet for [quietMs] (min [minMs], max [maxMs]). Much faster than fixed delays. */
    suspend fun waitForIdle(minMs: Long, quietMs: Long, maxMs: Long) {
        val start = android.os.SystemClock.uptimeMillis()
        delay(minMs)
        while (true) {
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastEventAt >= quietMs || now - start >= maxMs) return
            delay(50)
        }
    }
    override fun onInterrupt() {}

    override fun onDestroy() {
        instance = null
        agentJob?.cancel()
        recognizer?.destroy()
        tts?.shutdown()
        if (::overlay.isInitialized) overlay.destroy()
        scope.cancel()
        super.onDestroy()
    }

    fun refreshBubble() {
        if (prefs.showBubble) overlay.showBubble() else overlay.hideBubble()
    }

    private fun onBubbleTap() {
        when {
            isRunning -> stopAgent("Itinigil mo ang utos.")
            listening -> recognizer?.stopListening()
            else -> startListening()
        }
    }

    // ---------------- Voice ----------------

    private var voiceAttempt = 0

    /** Prefer Google's speech service (Honor may default to a different, weaker one). */
    private fun pickRecognizer(): android.content.ComponentName? {
        val svcs = packageManager.queryIntentServices(Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0)
        val g = svcs.firstOrNull { it.serviceInfo.packageName == "com.google.android.googlequicksearchbox" }
            ?: svcs.firstOrNull { it.serviceInfo.packageName.contains("google") }
            ?: svcs.firstOrNull()
        return g?.let { android.content.ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
    }

    fun isOnline(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    private fun onDeviceVoiceAvailable(): Boolean =
        Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)

    fun startListening() {
        voiceAttempt = 0
        listenOnce()
    }

    private fun listenOnce() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            toast("Kailangan ng mic permission. Buksan ang Axis at payagan ang mic.")
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Walang speech recognition sa phone na ito. I-install/i-update ang Google app.")
            return
        }
        recognizer?.destroy()
        // attempt 0: Google service + your language; 1: Google + en-US; 2: phone default service
        val offline = !isOnline()
        val useOnDevice = offline && onDeviceVoiceAvailable()
        val comp = if (voiceAttempt < 2) pickRecognizer() else null
        // offline: English only (offline Filipino packs are usually not available)
        val lang = if (offline || voiceAttempt > 0) "en-US" else prefs.language
        if (offline) overlay.layer.status = "Nakikinig (offline, English)…"
        val r = when {
            useOnDevice && Build.VERSION.SDK_INT >= 31 -> SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            comp != null -> SpeechRecognizer.createSpeechRecognizer(this, comp)
            else -> SpeechRecognizer.createSpeechRecognizer(this)
        }
        recognizer = r
        overlay.showLayer()
        overlay.layer.active = true
        overlay.layer.status = if (offline) "Nakikinig (offline, English)…" else "Nakikinig…"
        overlay.layer.caption = ""
        listening = true
        overlay.setBubbleListening(true, false)
        statusListener?.invoke("Nakikinig…")
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { overlay.layer.status = "Pinoproseso…" }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partialResults: Bundle?) {
                val p = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!p.isNullOrBlank()) overlay.layer.caption = p
            }
            override fun onResults(results: Bundle?) {
                listening = false
                overlay.setBubbleListening(false, false)
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) finishIdle("Wala akong narinig.") else runCommand(text)
            }
            override fun onError(error: Int) {
                // 5 client, 11 server disconnected, 12/13 language not supported/unavailable
                if (error in listOf(5, 11, 12, 13) && voiceAttempt < 2) {
                    voiceAttempt++
                    overlay.layer.status = "Nakikinig… (subok ${voiceAttempt + 1})"
                    r.destroy()
                    overlay.layer.postDelayed({ listenOnce() }, 250)
                    return
                }
                listening = false
                overlay.setBubbleListening(false, false)
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hindi kita narinig. Subukan ulit."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Walang internet. I-download ang English offline voice sa ⚙ Settings."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Kailangan ng mic permission."
                    11, 5 -> "Naputol ang voice service. I-update ang Google app, o i-tap si AXIS para mag-type."
                    12, 13 -> "Hindi suportado ang wika. Gawing en-US sa Settings."
                    else -> "Voice error ($error). I-tap si AXIS para mag-type na lang."
                }
                finishIdle(msg)
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            if (offline) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        r.startListening(intent)
    }

    fun speak(text: String) {
        if (!prefs.speakReplies || !ttsReady || text.isBlank()) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "axis")
    }

    // ---------------- Agent control ----------------

    fun runCommand(text: String) {
        agentJob?.cancel()
        overlay.showLayer()
        overlay.layer.active = true
        overlay.layer.caption = text
        overlay.layer.status = "Axis: sinisimulan…"
        overlay.setBubbleListening(false, true)
        statusListener?.invoke("Ginagawa: $text")
        agentJob = scope.launch {
            val result = try {
                Agent(this@AxisAccessibilityService).run(text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                "May error: ${e.message}"
            }
            finishIdle(result, speakIt = true)
        }
    }

    fun stopAgent(msg: String) {
        agentJob?.cancel()
        overlay.dismissConfirm()
        finishIdle(msg)
    }

    private fun finishIdle(msg: String, speakIt: Boolean = false) {
        overlay.layer.active = false
        overlay.layer.status = "Axis"
        overlay.layer.caption = msg
        overlay.layer.planner.bubble = null
        overlay.layer.reader.bubble = null
        overlay.layer.clicker.bubble = null
        overlay.setBubbleListening(false, false)
        overlay.hideLayerSoon()
        statusListener?.invoke(msg)
        if (speakIt) speak(msg)
    }

    suspend fun confirm(message: String): Boolean = suspendCancellableCoroutine { cont ->
        overlay.askConfirm(message) { ok -> if (cont.isActive) cont.resume(ok) }
        cont.invokeOnCancellation { overlay.dismissConfirm() }
    }

    // ---------------- Primitive actions ----------------

    fun screenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun currentPackage(): String = rootInActiveWindow?.packageName?.toString() ?: ""

    fun readScreen(): List<UiElement> {
        val (w, h) = screenSize()
        var root = rootInActiveWindow
        if (root == null) {
            root = windows.firstOrNull { it.isActive }?.root
        }
        return ScreenReader.read(root, w, h)
    }

    suspend fun gesture(path: Path, durationMs: Long): Boolean = suspendCancellableCoroutine { cont ->
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(gestureDescription: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    suspend fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        return gesture(p, 60)
    }

    suspend fun swipe(direction: String): Boolean {
        val (w, h) = screenSize()
        val p = Path()
        when (direction.lowercase()) {
            "up" -> { p.moveTo(w * 0.5f, h * 0.72f); p.lineTo(w * 0.5f, h * 0.28f) }       // content moves up = scroll down
            "down" -> { p.moveTo(w * 0.5f, h * 0.28f); p.lineTo(w * 0.5f, h * 0.72f) }
            "left" -> { p.moveTo(w * 0.85f, h * 0.5f); p.lineTo(w * 0.15f, h * 0.5f) }
            else -> { p.moveTo(w * 0.15f, h * 0.5f); p.lineTo(w * 0.85f, h * 0.5f) }
        }
        return gesture(p, 320)
    }

    suspend fun clickElement(e: UiElement): Boolean {
        val target = ScreenReader.clickableTarget(e.node)
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return tap(e.bounds.exactCenterX(), e.bounds.exactCenterY())
    }

    /** Types text visibly, a few letters at a time, so you can watch it. */
    suspend fun typeInto(e: UiElement?, text: String): Boolean {
        var node = e?.node
        if (node == null || !node.isEditable) {
            node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }
        if (node == null) return false
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        var ok = false
        val step = if (text.length > 60) 6 else 2
        var i = step
        while (true) {
            val part = text.take(i.coerceAtMost(text.length))
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, part)
            }
            ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (!ok || part.length >= text.length) break
            overlay.layer.clicker.bubble = "⌨ $part"
            delay(45)
            i += step
        }
        return ok
    }

    fun pressEnter(): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            val n = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            return n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    fun back() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun home() = performGlobalAction(GLOBAL_ACTION_HOME)

    /** "Close" an app: open Recents and swipe its card away, then go home. */
    suspend fun closeCurrentApp(): Boolean {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        delay(900)
        val (w, h) = screenSize()
        val p = Path().apply { moveTo(w * 0.5f, h * 0.55f); lineTo(w * 0.5f, h * 0.05f) }
        val ok = gesture(p, 250)
        delay(500)
        home()
        return ok
    }

    fun openApp(name: String): AppEntry? {
        val app = AppRepo.find(name) ?: return null
        return if (AppRepo.launch(this, app.pkg)) app else null
    }

    fun openUrl(url: String, pkg: String? = null): Boolean {
        val i = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg != null) i.setPackage(pkg)
        return try { startActivity(i); true } catch (e: Exception) {
            if (pkg != null) openUrl(url, null) else false
        }
    }

    fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
