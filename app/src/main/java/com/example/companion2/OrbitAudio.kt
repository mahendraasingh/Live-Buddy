package com.example.companion2

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.tanh
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray

// The soundscapes Orbit makes itself (no internet needed)
val SOUNDSCAPES = listOf("rain", "storm", "ocean", "wind", "fire", "brown noise", "pink noise", "ambient")

// Hand-picked stations for moods (SomaFM: listener-supported, no ads). Anything else is
// looked up in Radio Browser, a free, open directory of tens of thousands of stations.
private val CURATED = mapOf(
    "focus" to listOf("groovesalad" to "Groove Salad", "dronezone" to "Drone Zone", "deepspaceone" to "Deep Space One"),
    "chill" to listOf("groovesalad" to "Groove Salad", "lush" to "Lush", "fluid" to "Fluid"),
    "lounge" to listOf("secretagent" to "Secret Agent", "illstreet" to "Illinois Street Lounge"),
    "jazz" to listOf("sonicuniverse" to "Sonic Universe"),
    "ambient" to listOf("dronezone" to "Drone Zone", "deepspaceone" to "Deep Space One"),
    "80s" to listOf("u80s" to "Underground 80s"),
    "electronic" to listOf("beatblender" to "Beat Blender", "defcon" to "DEF CON Radio"),
    "folk" to listOf("folkfwd" to "Folk Forward"),
    "christmas" to listOf("christmas" to "Christmas Lounge")
)

// Words people use → the radio tag to look for
private val TAGS = mapOf(
    "lofi" to "lofi", "lo-fi" to "lofi", "study" to "lofi", "focus" to "focus", "concentrate" to "focus",
    "work" to "focus", "chill" to "chill", "relax" to "chill", "calm" to "chill", "jazz" to "jazz",
    "lounge" to "lounge", "ambient" to "ambient", "classical" to "classical", "piano" to "piano",
    "80s" to "80s", "eighties" to "80s", "70s" to "70s", "90s" to "90s", "rock" to "rock", "pop" to "pop",
    "country" to "country", "hip hop" to "hip hop", "rap" to "hip hop", "electronic" to "electronic",
    "dance" to "dance", "house" to "house", "techno" to "techno", "folk" to "folk", "blues" to "blues",
    "soul" to "soul", "funk" to "funk", "reggae" to "reggae", "metal" to "metal", "indie" to "indie",
    "news" to "news", "talk" to "talk", "christmas" to "christmas", "latin" to "latin"
)

// A colour for the eyes to take on, per kind of music (no album art on the radio)
private val MOOD_COLORS = mapOf(
    "focus" to 0xFF7FB8FF.toInt(), "chill" to 0xFFB794FF.toInt(), "lofi" to 0xFFB794FF.toInt(),
    "jazz" to 0xFFFFB86B.toInt(), "lounge" to 0xFFFFB86B.toInt(), "ambient" to 0xFF6BE3FF.toInt(),
    "classical" to 0xFFFFE3A3.toInt(), "rain" to 0xFF8FB8FF.toInt(), "storm" to 0xFF9AA6FF.toInt(),
    "ocean" to 0xFF5CD6FF.toInt(), "fire" to 0xFFFF9A5C.toInt(), "wind" to 0xFFBFD4E6.toInt()
)

// Music Orbit plays by itself, with no account or app: internet radio, and soundscapes it
// makes on the phone. MusicControl decides when to use this.
class OrbitAudio(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val client = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()

    @Volatile var title = ""           // the station or soundscape
        private set
    @Volatile var kind = ""            // "radio", "sounds", or "" when nothing's loaded
        private set
    @Volatile var paused = false
        private set
    @Volatile var color: Int? = null
        private set
    val playing get() = kind.isNotEmpty() && !paused
    // Called when a station or soundscape starts: (its name, "radio" or "sounds")
    @Volatile var onStarted: ((String, String) -> Unit)? = null

    // How loud (0..1), on top of the phone's media volume: lowered while you talk, faded by the sleep timer
    @Volatile private var duckLevel = 1f
    @Volatile private var duckTarget = 1f
    // Radio: did the station start? (null = still trying; false = none of them would play)
    @Volatile private var started: Boolean? = null
    private var failures = 0
    @Volatile private var fadeLevel = 1f
    private val level get() = duckLevel * fadeLevel

    // Radio
    private var player: MediaPlayer? = null
    private var stations: List<Pair<String, String>> = emptyList()  // (name, stream address)
    private var stationIndex = 0
    private var mood = ""

    // Soundscapes
    @Volatile private var generation = 0
    private var soundscape = ""

    // ---- Radio ----

    // "jazz", "something chill", "BBC Radio 4": finds stations and starts the first that works.
    // Waits on the internet, so call from a background thread. Returns what happened, in words.
    fun playRadio(what: String): String {
        val words = what.lowercase()
        mood = TAGS.entries.firstOrNull { words.contains(it.key) }?.value ?: ""
        val found = mutableListOf<Pair<String, String>>()
        CURATED[mood]?.forEach { (id, name) -> found += "SomaFM $name" to "https://ice1.somafm.com/$id-128-mp3" }
        try {
            found += if (mood.isNotEmpty()) search("tag=${Uri.encode(mood)}") else search("name=${Uri.encode(what.trim())}")
            if (found.isEmpty()) found += search("tag=${Uri.encode(words.trim())}")
        } catch (e: Exception) {
            Log.w("Orbit", "Radio search failed", e)
            if (found.isEmpty()) return "Couldn't reach the radio directory (is the internet on?)"
        }
        if (found.isEmpty()) return "Couldn't find a radio station for \"$what\". Try a genre, like jazz or lofi."
        stations = found.distinctBy { it.second }
        stationIndex = 0
        started = null
        failures = 0
        main.post { startStation() }
        color = MOOD_COLORS[mood]
        // Wait until a station is really playing (or they all failed), so Orbit only says it's
        // playing when you can actually hear it
        val giveUpAt = System.currentTimeMillis() + 15_000
        while (started == null && System.currentTimeMillis() < giveUpAt) Thread.sleep(200)
        val kindOfMusic = if (mood.isEmpty()) what else mood
        return when (started) {
            true -> "Playing $title (internet radio, $kindOfMusic)"
            false -> "None of the radio stations would play just now (the internet may be slow). Say so briefly."
            null -> "Starting $title (internet radio, $kindOfMusic); it may take a few seconds to begin"
        }
    }

    // Radio Browser: the most popular working stations that stream securely (https)
    private fun search(query: String): List<Pair<String, String>> {
        val servers = listOf("de1", "at1", "nl1")
        for (server in servers) {
            try {
                val request = Request.Builder()
                    .url(
                        "https://$server.api.radio-browser.info/json/stations/search?$query" +
                            "&order=clickcount&reverse=true&hidebroken=true&limit=40"
                    )
                    .header("User-Agent", "Orbit/1.0 (github.com/dinosaurmike/Orbit)")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val list = JSONArray(response.body?.string().orEmpty())
                    return (0 until list.length()).map { list.getJSONObject(it) }
                        .map { it.optString("name").trim() to it.optString("url_resolved") }
                        .filter { it.second.startsWith("https://") && it.first.isNotBlank() }
                        .take(12)
                }
            } catch (e: Exception) {
                Log.w("Orbit", "Radio server $server didn't answer", e)
            }
        }
        return emptyList()
    }

    // Starts the current station (on the main thread); a station that won't play moves on to the next
    private fun startStation() {
        stopSoundscape()
        releasePlayer()
        val (name, address) = stations.getOrNull(stationIndex) ?: return
        title = name
        kind = "radio"
        paused = false
        askForAudio()
        onStarted?.invoke(name, "radio")
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            mp.setDataSource(address)
            mp.setOnPreparedListener {
                it.setVolume(level, level)
                if (!paused) it.start()
                started = true
                failures = 0
            }
            mp.setOnErrorListener { _, _, _ ->
                stationFailed()
                true
            }
            mp.setOnCompletionListener { nextStation() }  // a stream that ends has dropped
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.w("Orbit", "Station $name failed", e)
            stationFailed()
        }
    }

    // A station wouldn't play: try the next, unless every one has failed in a row
    private fun stationFailed() {
        failures++
        if (failures >= stations.size) {
            Log.w("Orbit", "No radio station would play")
            started = false
            kind = ""
            title = ""
            main.post { releasePlayer() }
            audio.abandonAudioFocusRequest(focus)
        } else {
            nextStation()
        }
    }

    private fun nextStation() {
        if (stations.isEmpty() || kind != "radio") return
        stationIndex = (stationIndex + 1) % stations.size
        main.post { startStation() }
    }

    private fun releasePlayer() {
        player?.let {
            try {
                it.reset()
            } catch (_: Exception) {
            }
            it.release()
        }
        player = null
    }

    // ---- Soundscapes ----

    fun playSoundscape(name: String): String {
        val wanted = SOUNDSCAPES.firstOrNull { name.lowercase().contains(it.substringBefore(" ")) }
            ?: when {
                "noise" in name.lowercase() || "white" in name.lowercase() -> "pink noise"
                "thunder" in name.lowercase() -> "storm"
                "wave" in name.lowercase() || "sea" in name.lowercase() -> "ocean"
                "fireplace" in name.lowercase() || "camp" in name.lowercase() -> "fire"
                else -> "ambient"
            }
        main.post {
            releasePlayer()
            stopSoundscape()
            soundscape = wanted
            title = wanted.replaceFirstChar { it.uppercase() } + if (wanted.endsWith("noise")) "" else " sounds"
            kind = "sounds"
            paused = false
            color = MOOD_COLORS[wanted.substringBefore(" ")]
            askForAudio()
            onStarted?.invoke(title, "sounds")
            val mine = ++generation
            thread(name = "soundscape") { synthesize(wanted, mine) }
        }
        return "Playing $wanted (made by Orbit, no internet needed)"
    }

    private fun stopSoundscape() {
        generation++
    }

    // Makes the soundscape, a moment at a time, until it's stopped. Everything is generated
    // from noise and simple tones, gently filtered, so it never repeats and needs no files.
    private fun synthesize(name: String, mine: Int) {
        val rate = 32_000
        val block = 1024
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
