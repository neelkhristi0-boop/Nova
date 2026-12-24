package com.laughterlabs.nova

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale

/**
 * Boba's face. Works like Gemini:
 *  - "Hey Boba" from anywhere (WakeWordService), or long-press power (default assistant)
 *  - it listens straight away, answers, and keeps listening until you stop talking or say "bye".
 */
class MainActivity : Activity() {

    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var status: TextView
    private lateinit var mic: Button
    private lateinit var input: EditText
    private lateinit var controlBtn: Button
    private lateinit var wakeBtn: Button
    private lateinit var assistantBtn: Button

    private lateinit var engine: CommandEngine
    private lateinit var tts: TextToSpeech
    private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var utteranceId = 0
    /** Some phones' speech engines reject "en-IN"; then we just use the phone's default language. */
    private var useIndianEnglish = true

    /** True while we're in a back-and-forth conversation (Boba re-listens after each answer). */
    private var inConversation = false
    private var endAfterReply = false
    private var foreground = false

    private val bye = Regex("^(stop|bye|goodbye|good bye|that's all|thats all|that is all|nothing|no thanks|cancel|exit|close)\\b.*")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        engine = CommandEngine(
            ctx = this,
            say = { text -> runOnUiThread { speak(text) } },
            hideNova = { runOnUiThread { moveTaskToBack(true) } },
        )

        tts = TextToSpeech(this) { code ->
            if (code == TextToSpeech.SUCCESS) {
                tts.language = Locale("en", "IN")
                tts.setSpeechRate(1.25f)
                ttsReady = true
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { runOnUiThread { afterReply() } }
                    override fun onDone(id: String?) { runOnUiThread { afterReply() } }
                })
            }
        }

        askPermissions()
        NovaNotification.show(this)
        if (Prefs.wakeEnabled(this) && hasMic()) WakeWordService.start(this)
        addLog("Boba", "Online. Say \"Hey Boba\", tap the mic, or type. Say \"help\" for what I can do.")
        if (savedInstanceState == null) handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        active = true
        refreshButtons()
    }

    override fun onPause() {
        foreground = false
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!popupOpen) active = false
        if (!listening && !popupOpen) endConversation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val wantsListen = i?.getBooleanExtra(EXTRA_LISTEN, false) == true ||
            i?.action == Intent.ACTION_ASSIST || i?.action == Intent.ACTION_VOICE_COMMAND ||
            // One tap on the Boba icon = start listening at once.
            (i?.action == Intent.ACTION_MAIN && hasMic())
        if (!wantsListen) return
        i?.removeExtra(EXTRA_LISTEN)
        engine.cancel() // calling Boba again interrupts the job it was doing
        inConversation = true
        // A tiny pause so the screen is really in front; Android gives background screens a silent mic.
        mic.postDelayed({ startListening() }, 200)
    }

    // ---------------- Conversation flow ----------------

    /** Called when Boba finishes speaking. Decides whether to keep listening (like Gemini Live). */
    private fun afterReply() {
        when {
            engine.awaitingConfirm -> startListening()
            engine.counting -> status.text = "Sending… tap the mic to stop."
            endAfterReply -> { endAfterReply = false; endConversation() }
            inConversation && foreground -> startListening()
            else -> endConversation()
        }
    }

    private fun endConversation() {
        inConversation = false
        WakeWordService.conversationActive = false
        WakeWordService.send(this, WakeWordService.ACTION_RESUME)
        status.text = if (WakeWordService.running) "Say \"Hey Boba\" or tap the mic." else "Tap the mic and speak."
    }

    // ---------------- Voice ----------------

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Every speech engine on this phone, best first. Phones differ a lot in which one accepts Boba, so we try
     * them one after another and remember the one that worked. When Boba is the default assistant, Android points
     * the "default" engine at Boba itself, so that one is skipped.
     */
    private fun voiceEngines(): List<String> {
        val all = packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != packageName }
        val list = mutableListOf<String>()
        val default = Settings.Secure.getString(contentResolver, "voice_recognition_service")
            ?.let { ComponentName.unflattenFromString(it) }
        if (default != null && default in all) list += default.flattenToString()
        all.sortedBy {
            when {
                it.packageName == "com.google.android.googlequicksearchbox" -> 0
                it.packageName == "com.google.android.as" -> 3 // live-captions engine, not meant for other apps
                it.packageName.startsWith("com.google") -> 1
                else -> 2
            }
        }.forEach { list += it.flattenToString() }
        if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) list += ON_DEVICE
        val worked = Prefs.voiceEngine(this)
        return list.distinct().sortedBy { if (it == worked) 0 else 1 }
    }

    /** Engines still to try in this attempt, and why the earlier ones failed. */
    private var enginesLeft = listOf<String>()
    private val failures = mutableListOf<String>()
    private var engineNow = ""
    /** Each attempt has its own number, so late answers from an old engine are ignored. */
    private var attempt = 0
    private var popupOpen = false
    private var silentTries = 0

    private fun startListening() {
        if (listening || popupOpen) return
        if (!hasMic()) { askPermissions(); return }
        if (ttsReady) tts.stop()
        inConversation = true
        // Free the microphone from the "Hey Boba" listener first.
        WakeWordService.conversationActive = true
        val wasBusy = WakeWordService.releaseMic()
        listening = true
        setMicActive(true)
        status.text = "Listening…"
        failures.clear()
        enginesLeft = voiceEngines()
        mic.postDelayed({ if (listening) nextEngine() }, if (wasBusy) 150L else 0L)
    }

    private fun nextEngine() {
        resetRecognizer()
        val name = enginesLeft.firstOrNull()
        if (name == null) { voicePopup(); return }
        enginesLeft = enginesLeft.drop(1)
        engineNow = name
        val me = ++attempt
        try {
            val rec = if (name == ON_DEVICE && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else SpeechRecognizer.createSpeechRecognizer(this, ComponentName.unflattenFromString(name))
            recognizer = rec
            rec.setRecognitionListener(Ears(me))
            rec.startListening(speechIntent())
        } catch (e: Exception) {
            engineFailed(me, e.javaClass.simpleName)
            return
        }
        // An engine that never even says "ready" is dead: move on.
        mic.postDelayed({ if (me == attempt && listening && !ready) engineFailed(me, "no answer") }, 2500)
    }

    private fun speechIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        if (useIndianEnglish) putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // Answer sooner after you stop talking (engines may ignore this).
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
    }

    private fun engineFailed(me: Int, why: String) {
        if (me != attempt) return
        failures += "${engineNow.substringBefore('/')}: $why"
        if (Prefs.voiceEngine(this) == engineNow) Prefs.setVoiceEngine(this, "")
        nextEngine()
    }

    /** Last resort that works on nearly every phone: Google's own voice window. */
    private fun voicePopup() {
        attempt++
        listening = false
        setMicActive(false)
        try {
            popupOpen = true
            @Suppress("DEPRECATION")
            startActivityForResult(speechIntent().putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Boba"), VOICE_POPUP)
        } catch (e: Exception) {
            popupOpen = false
            endConversation()
            status.text = "Voice isn't working on this phone yet."
            addLog("Boba", "I couldn't start any voice engine. Update the Google app and \"Speech Recognition & Synthesis\" in Play Store. " +
                "Details: ${failures.joinToString("; ").ifEmpty { "no engine found" }}")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(request, result, data)
        if (request != VOICE_POPUP) return
        popupOpen = false
        val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (text.isNullOrBlank()) endConversation() else onUserText(text)
    }

    private fun resetRecognizer() {
        attempt++
        ready = false
        mic.removeCallbacks(quick)
        try { recognizer?.destroy() } catch (e: Exception) {}
        recognizer = null
    }

    private fun stopListening() {
        resetRecognizer()
        listening = false
        setMicActive(false)
        endConversation()
    }

    private var ready = false
    private var heard = ""
    /** Short commands ("open WhatsApp") run as soon as the words stop changing, without waiting for the engine. */
    private val quick = Runnable { if (listening && AgentRules.isQuick(heard)) finish(heard) }

    private fun finish(text: String) {
        Prefs.setVoiceEngine(this, engineNow)
        silentTries = 0
        resetRecognizer()
        listening = false
        setMicActive(false)
        onUserText(text)
    }

    private inner class Ears(private val me: Int) : RecognitionListener {
        private val old get() = me != attempt || !listening
        override fun onReadyForSpeech(params: Bundle?) { if (!old) { ready = true; heard = ""; status.text = "Listening… speak now" } }
        override fun onBeginningOfSpeech() { if (!old) ready = true }
        override fun onRmsChanged(rmsdB: Float) {
            if (old) return
            val s = 1f + (rmsdB.coerceIn(0f, 10f) / 40f)
            mic.scaleX = s; mic.scaleY = s
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {
            if (old) return
            status.text = "Thinking…"
            // Some engines go silent here and never answer.
            mic.postDelayed({ if (!old) { if (heard.isNotBlank()) finish(heard) else engineFailed(me, "no result") } }, 5000)
        }
        override fun onError(error: Int) {
            if (old) return
            if (heard.isNotBlank()) { finish(heard); return } // it did hear you, it only failed at the end
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                    // Two silent tries in a row usually means this engine gets no sound: use another one next time.
                    if (++silentTries >= 2) {
                        silentTries = 0
                        if (enginesLeft.isNotEmpty()) { engineFailed(me, "heard nothing"); return }
                    }
                    stopListening()
                    status.text = "I didn't hear anything. Tap the mic and speak."
                }
                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> {
                    if (useIndianEnglish) { useIndianEnglish = false; enginesLeft = listOf(engineNow) + enginesLeft }
                    engineFailed(me, "language")
                }
                else -> engineFailed(me, "error $error")
            }
        }
        override fun onResults(results: Bundle?) {
            if (old) return
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            val best = if (text.isNullOrBlank()) heard else text
            if (best.isBlank()) { stopListening(); status.text = "I didn't hear anything. Tap the mic and speak." } else finish(best)
        }
        override fun onPartialResults(partial: Bundle?) {
            if (old) return
            val t = partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (t.isNullOrBlank() || t == heard) return
            heard = t
            status.text = "“$t”"
            mic.removeCallbacks(quick)
            mic.postDelayed(quick, 600)
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun onUserText(text: String) {
        addLog("You", text)
        status.text = "Thinking…"
        if (!engine.awaitingConfirm && bye.matches(text.lowercase(Locale.ROOT).trim())) {
            endAfterReply = true
            speak("Okay, I'm here if you need me.")
            return
        }
        engine.handle(text)
    }

    private fun speak(text: String) {
        addLog("Boba", text)
        if (!ttsReady || tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u${utteranceId++}") != TextToSpeech.SUCCESS) afterReply()
    }

    // ---------------- UI ----------------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val cyan = Color.parseColor("#22D3EE")
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#05080F"))
            setPadding(dp(16), dp(36), dp(16), dp(16))
        }

        root.addView(TextView(this).apply {
            text = "B O B A"
            setTextColor(cyan)
            textSize = 28f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        status = TextView(this).apply {
            text = "Tap the mic and speak."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(8))
        }
        root.addView(status)

        logView = TextView(this).apply {
            setTextColor(Color.parseColor("#E2E8F0"))
            textSize = 15f
            setLineSpacing(0f, 1.2f)
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply { addView(logView) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        mic = Button(this).apply {
            text = "🎙"
            textSize = 34f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#0B1726"))
                setStroke(dp(3), cyan)
            }
            setOnClickListener {
                if (engine.cancel()) speak("Stopped. Nothing was sent.")
                else if (listening) stopListening() else startListening()
            }
        }
        root.addView(mic, LinearLayout.LayoutParams(dp(104), dp(104)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(10); bottomMargin = dp(10)
        })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        input = EditText(this).apply {
            hint = "Type a command…"
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEND) { sendTyped(); true } else false
            }
        }
        row.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply { text = "Send"; setOnClickListener { sendTyped() } })
        root.addView(row)

        val half = { LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) }

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wakeBtn = Button(this).apply { setOnClickListener { toggleWake() } }
        assistantBtn = Button(this).apply { setOnClickListener { openAssistantSettings() } }
        row1.addView(wakeBtn, half())
        row1.addView(assistantBtn, half())
        root.addView(row1)

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controlBtn = Button(this).apply {
            setOnClickListener { openPhoneControlSettings() }
        }
        row2.addView(controlBtn, half())
        row2.addView(Button(this).apply { text = "AI brain"; setOnClickListener { showAiKeyDialog() } }, half())
        root.addView(row2)

        setContentView(root)
    }

    private fun refreshButtons() {
        controlBtn.text = if (NovaAccessibilityService.instance != null) "Phone control: ON" else "Turn on phone control"
        wakeBtn.text = if (Prefs.wakeEnabled(this)) "\"Hey Boba\": ON" else "\"Hey Boba\": OFF"
        assistantBtn.text = if (isDefaultAssistant()) "Default assistant ✓" else "Make default assistant"
    }

    private fun toggleWake() {
        val on = !Prefs.wakeEnabled(this)
        if (on && !hasMic()) { askPermissions(); return }
        Prefs.setWakeEnabled(this, on)
        if (on) {
            askBatteryExemption()
            WakeWordService.start(this)
            addLog("Boba", "Hands-free on. First time, I download a small offline voice model (about 36 MB), then just say \"Hey Boba\" from anywhere.")
        } else {
            WakeWordService.stop(this)
            addLog("Boba", "Hands-free off.")
        }
        refreshButtons()
    }

    /**
     * Android 13+ blocks phone control for apps installed from an APK ("Restricted setting").
     * The fix is in Boba's App info page: ⋮ menu → "Allow restricted settings". We explain that first.
     */
    private fun openPhoneControlSettings() {
        if (Build.VERSION.SDK_INT >= 33) {
            AlertDialog.Builder(this)
                .setTitle("Turn on phone control")
                .setMessage("1. Tap Accessibility below → Installed apps → Boba → switch On.\n\n" +
                    "If the switch is greyed out or says \"Restricted setting\": tap App info below, " +
                    "then the ⋮ menu (top right) → \"Allow restricted settings\", then come back and try step 1 again.")
                .setPositiveButton("Accessibility") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .setNeutralButton("App info") { _, _ ->
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
                .show()
        } else {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    /** Stops the phone from killing the "Hey Boba" listener to save battery (big issue on Xiaomi/Vivo/Oppo/Realme). */
    private fun askBatteryExemption() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            addLog("Boba", "Tap Allow so your phone doesn't switch off \"Hey Boba\" in the background.")
        } catch (e: Exception) {}
    }

    private fun isDefaultAssistant(): Boolean {
        val cur = Settings.Secure.getString(contentResolver, "voice_interaction_service") ?: return false
        return cur.startsWith("$packageName/")
    }

    private fun openAssistantSettings() {
        addLog("Boba", "In the screen that opens choose: Default digital assistant app → Boba. Then long-press the power button (or swipe up from a bottom corner) to call me from any app.")
        try {
            startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    private fun sendTyped() {
        val t = input.text.toString().trim()
        if (t.isNotEmpty()) { input.setText(""); onUserText(t) }
    }

    private fun setMicActive(on: Boolean) {
        (mic.background as? GradientDrawable)?.setColor(Color.parseColor(if (on) "#0E7490" else "#0B1726"))
        if (!on) { mic.scaleX = 1f; mic.scaleY = 1f }
    }

    private fun addLog(who: String, text: String) {
        val prefix = if (logView.text.isEmpty()) "" else "\n\n"
        logView.append("$prefix$who: $text")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun showAiKeyDialog() {
        val box = EditText(this).apply {
            hint = "Paste free Gemini API key"
            setText(Prefs.aiKey(this@MainActivity))
        }
        AlertDialog.Builder(this)
            .setTitle("AI brain (free)")
            .setMessage("With this key Boba can do whole jobs: open apps, search, write and send.\n\n1. Tap Get free key and sign in with Google.\n2. Create API key, copy it, come back and paste it here.\n\nWhile Boba does a job, the text on your screen goes to Google's AI, and on the free plan Google may use it to improve its products. Bank, payment and password screens are never sent.")
            .setView(box)
            .setPositiveButton("Save") { _, _ -> Prefs.setAiKey(this, box.text.toString().trim()) }
            .setNeutralButton("Get free key") { _, _ -> Actions.openUrl(this, "https://aistudio.google.com/apikey") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun askPermissions() {
        val wanted = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.SEND_SMS,
        )
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        NovaNotification.show(this)
        if (Prefs.wakeEnabled(this) && hasMic()) WakeWordService.start(this)
        if (hasMic()) startListening()
    }

    override fun onDestroy() {
        resetRecognizer()
        tts.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_LISTEN = "listen"
        private const val ON_DEVICE = "on-device"
        private const val VOICE_POPUP = 7
        /** True while Boba is really hearing you or has a conversation on screen. */
        @Volatile var active = false
            private set
    }
}
