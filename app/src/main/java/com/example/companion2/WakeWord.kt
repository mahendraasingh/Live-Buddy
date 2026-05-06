package com.example.companion2

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.LibVosk
import org.vosk.LogLevel
import org.vosk.Model
import org.vosk.Recognizer

// Vosk's small English speech model (free, offline). Downloaded once, on first use.
const val WAKE_MODEL_NAME = "vosk-model-small-en-us-0.15"
const val WAKE_MODEL_URL = "https://alphacephei.com/vosk/models/$WAKE_MODEL_NAME.zip"

// Some wake words aren't in the speech model's dictionary, or it tends to hear them as two
// words, so they're listened for as the everyday words they sound like
private val ORBY = listOf("or be", "or bee", "orb e", "or b")
private val SOUNDS_LIKE = mapOf(
    "orby" to ORBY, "orbie" to ORBY, "orbee" to ORBY,
    "orbit" to listOf("orbit", "or bit", "orb it")
)

// The wake words from settings ("orbit, orby"), as the speech model should hear them
fun wakePhrases(text: String) = text.split(",")
    .map { it.trim().lowercase() }
    .filter { it.isNotEmpty() }
    .flatMap { SOUNDS_LIKE[it] ?: listOf(it) }
    .distinct()

// True if every wake word is one of Orbit's own names, which its fast ear knows
fun onlyOrbitNames(text: String) = text.split(",")
    .map { it.trim().lowercase() }
    .filter { it.isNotEmpty() }
    .let { words -> words.isNotEmpty() && words.all { it in OrbitEar.NAMES } }

// Listens for the wake words entirely on the phone. No sound leaves the phone for this.
// For Orbit's own names it uses its fast ear (OrbitEar: a small model trained just for "Orbit",
// which fires the moment the name ends). For any other wake word it uses Vosk, a free offline
// speech recognizer listening for the wake words versus "anything else".
class WakeWord(private val context: Context, private val settings: Settings) {
    @Volatile var status = "Off"                 // shown on the settings screen
    @Volatile var onHeard: (() -> Unit)? = null  // called (on a background thread) when heard
    // Called as soon as it hears what might be the start of its name ("or…"), before it's sure:
    // so music can drop straight away while you're still saying it
    @Volatile var onMaybe: (() -> Unit)? = null
    // For checking it works (shown on the settings screen): what it last heard, when sound last
    // reached it, and when it last heard the wake word
    @Volatile var lastHeard = ""
    @Volatile var lastSoundAt = 0L
    @Volatile var lastWakeAt = 0L
    private val worker = Executors.newSingleThreadExecutor()
    private val queued = AtomicInteger(0)
    @Volatile private var model: Model? = null
    @Volatile private var ear: OrbitEar? = null
    // Learning your voice (Settings → Orbit → Teach it your voice): its own ear, fresh each time
    @Volatile var training: VoiceTraining? = null
        private set
    @Volatile private var trainingEar: OrbitEar? = null
    val myVoiceFolder get() = File(context.filesDir, "my_voice")
    // Listening with its own fast model right now (not the speech recognizer)
    val fastEarActive get() = ear != null && settings.fastWake && onlyOrbitNames(settings.wakePhrase)
    // Only touched on the worker thread: when the fast ear last fired or last thought "maybe"
    private var earFiredAt = 0L
    private var earMaybeAt = 0L
    private var earStreak = 0  // how many 80 ms steps in a row have sounded sure
    @Volatile private var preparing = false
    // Only touched on the worker thread
    private var recognizer: Recognizer? = null
    private var phrasesInUse = emptyList<String>()

    private val modelDir get() = File(context.filesDir, "vosk")
    private val readyMarker get() = File(modelDir, "ready")

    // Downloads the speech model (first time only) and loads it. Safe to call again.
    fun prepare() {
        if (settings.fastWake && onlyOrbitNames(settings.wakePhrase)) {
            if (ear == null) {
                try {
                    ear = OrbitEar(context)
                } catch (e: Exception) {
                    Log.e("Orbit", "Fast wake word failed to load; using the speech recognizer", e)
                }
            }
            if (ear != null) {
                status = "Ready (fast ear) · say \"${settings.wakePhrase.trim()}\""
                return
            }
        }
        if (model != null) {
            status = "Ready · say \"${settings.wakePhrase.trim()}\""
            return
        }
        if (preparing) return
        preparing = true
        thread(name = "wake-word-setup") {
            try {
                if (!readyMarker.exists()) download()
                status = "Loading the speech model…"
                LibVosk.setLogLevel(LogLevel.WARNINGS)
                model = Model(File(modelDir, WAKE_MODEL_NAME).absolutePath)
                status = "Ready · say \"${settings.wakePhrase.trim()}\""
            } catch (e: Exception) {
                Log.e("Orbit", "Wake word setup failed", e)
                status = "Couldn't set up the wake word: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                preparing = false
            }
        }
    }

    private fun download() {
        status = "Downloading the speech model (about 40 MB)…"
        modelDir.deleteRecursively()
        modelDir.mkdirs()
        val request = Request.Builder().url(WAKE_MODEL_URL).build()
        OkHttpClient().newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("download failed (error ${response.code})")
            val body = response.body ?: throw IOException("download was empty")
            val total = body.contentLength()
            val counted = CountingStream(body.byteStream()) { done ->
                if (total > 0) status = "Downloading the speech model… ${done * 100 / total}%"
            }
            ZipInputStream(counted.buffered()).use { zip -> unzip(zip) }
        }
        readyMarker.writeText("ok")
    }

    private fun unzip(zip: ZipInputStream) {
        val root = modelDir.canonicalPath + File.separator
        var entry = zip.nextEntry
        while (entry != null) {
            val out = File(modelDir, entry.name)
            // Never write outside the model folder, whatever the download contains
            if (!out.canonicalPath.startsWith(root)) throw IOException("unexpected file in download")
