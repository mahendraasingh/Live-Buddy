package com.example.companion2

import android.content.Context
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Base64
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

// Ten voices to choose from (Gemini's built-in voices): a word for how each sounds, and
// whether it reads as female, male, or in between. Google doesn't label any voice as
// gender-neutral; the "Neutral" two are the ones that sit between, so trust your ears.
class Voice(val name: String, val sound: String, val kind: String)

val VOICE_KINDS = listOf("Female", "Male", "Neutral")

val VOICES = listOf(
    Voice("Kore", "Firm", "Female"),
    Voice("Aoede", "Breezy", "Female"),
    Voice("Leda", "Youthful", "Female"),
    Voice("Sulafat", "Warm", "Female"),
    Voice("Puck", "Upbeat", "Male"),
    Voice("Charon", "Informative", "Male"),
    Voice("Fenrir", "Excitable", "Male"),
    Voice("Achird", "Friendly", "Male"),
    Voice("Zephyr", "Bright", "Neutral"),
    Voice("Achernar", "Soft", "Neutral")
)

// Voice samples for settings: tap a voice to hear it before choosing. Each sample is made once,
// through the same live Gemini connection Orbit talks with (so it's exactly how it will sound;
// Gemini's text-to-speech is the backup), and kept on the phone, so hearing it again is
// instant and doesn't use your Gemini allowance.
class VoiceSamples(private val context: Context) {
    @Volatile var loading: String? = null   // the voice being fetched
        private set
    @Volatile var playing: String? = null   // the voice playing right now
        private set
    @Volatile var problem = ""
        private set
    @Volatile private var request = 0       // newest tap wins
    private var track: AudioTrack? = null
    private val client = OkHttpClient.Builder().readTimeout(40, TimeUnit.SECONDS).build()

    fun play(key: String, voice: String, name: String) {
        stop()
        val mine = ++request
        problem = ""
        val line = "Hi, I'm ${name.ifBlank { "Orbit" }}! I'll be right here on your desk whenever you need me."
        val folder = File(context.filesDir, "voice_samples")
        // Samples saved by older versions (some read their stage directions aloud): start fresh
        folder.listFiles()?.filter { !it.name.startsWith(CACHE_VERSION) }?.forEach { it.delete() }
        val file = File(folder, "$CACHE_VERSION$voice-${line.hashCode()}.pcm")
        thread(name = "voice-sample") {
            try {
                if (!file.exists()) {
                    if (key.isBlank()) {
                        problem = "Add your Gemini key above to hear samples."
                        return@thread
                    }
                    loading = voice
                    val pcm = fetch(key, voice, line)
                    file.parentFile?.mkdirs()
                    file.writeBytes(pcm)
                }
                if (mine != request) return@thread  // another voice was tapped meanwhile
                loading = null
                // Samples play at the phone's media volume: say so if that's turned right down
                val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) {
                    problem = "Your media volume is off. Turn it up (volume buttons) to hear samples."
                }
                start(file.readBytes(), voice, mine)
            } catch (e: Exception) {
                Log.w("Orbit", "Voice sample failed", e)
                if (mine == request) problem = "Couldn't get a sample: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                if (mine == request && loading == voice) loading = null
            }
        }
    }

    @Synchronized
    fun stop() {
        request++
        loading = null
        playing = null
        track?.let {
            try {
                it.pause()  // cut off right away (stop() would play out what's queued)
                it.flush()
            } catch (_: Exception) {}
            it.release()
        }
        track = null
    }

    @Synchronized
    private fun start(raw: ByteArray, voice: String, mine: Int) {
        if (mine != request || raw.size < 2) return
        val pcm = smooth(raw)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(SAMPLE_RATE)  // half a second; the rest streams in
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        playing = voice
        // Feed it the sound, let it play out, then clear "playing"
        thread(name = "voice-sample-play") {
            try {
                t.write(pcm, 0, pcm.size)
                Thread.sleep(600)  // what's still in the buffer
            } catch (_: Exception) {
                // stopped (another voice was tapped, or settings closed)
            }
            if (mine == request) playing = null
        }
    }

    // Says a line out loud in this voice, straight away (not kept): for news from agents on the
    // computer. Plays at media volume. `done` gets whether it worked.
    fun say(key: String, voice: String, line: String, done: (Boolean) -> Unit = {}) {
        if (key.isBlank() || line.isBlank()) return done(false)
        thread(name = "voice-say") {
            val ok = try {
                val pcm = trimSilence(fetch(key, voice, line, reading = true))
                stop()
                start(pcm, voice, request)
                true
            } catch (e: Exception) {
                Log.w("Orbit", "Couldn't say the news", e)
                false
            }
            done(ok)
        }
    }

    // ---- Quick replies to its name ----
    // "Yes?", "Mm-hm?"… in Orbit's own voice, recorded once per voice and kept on the phone, so it
    // can answer the instant it hears its name (opening a conversation with Gemini takes a moment).

    private fun replyFile(voice: String, line: String) =
        File(File(context.filesDir, "wake_replies"), "$CACHE_VERSION$voice-${line.hashCode()}.pcm")

    @Volatile private var preparingReplies = false
    @Volatile private var replyFailedAt = 0L

    // Records any replies this voice doesn't have yet, in the background. Cheap to call again; after
    // a failure (no internet, Gemini's daily limit) it waits 10 minutes before trying again.
    fun prepareReplies(key: String, voice: String) {
        val missing = REPLY_LINES.filter { !replyFile(voice, it).exists() }
        if (missing.isEmpty()) {
            replyStatus = "Quick replies: ready (\"Yes?\", \"Mm-hm?\"…)"
            return
        }
        if (key.isBlank()) {
            replyStatus = "Quick replies: need a Gemini key first"
            return
        }
        if (preparingReplies || System.currentTimeMillis() - replyFailedAt < 10 * 60_000) return
        preparingReplies = true
        thread(name = "wake-replies") {
            try {
                for ((i, line) in missing.withIndex()) {
                    replyStatus = "Quick replies: recording them in this voice… (${i + 1} of ${missing.size})"
                    val pcm = trimSilence(fetch(key, voice, line))
                    if (pcm.size < SAMPLE_RATE / 10) continue  // under 50 ms: nothing usable came back
                    val file = replyFile(voice, line)
                    file.parentFile?.mkdirs()
                    file.writeBytes(pcm)
                }
                val ready = REPLY_LINES.count { replyFile(voice, it).exists() }
                replyStatus = if (ready > 0) "Quick replies: ready (\"Yes?\", \"Mm-hm?\"…)"
                else "Quick replies: nothing came back from Gemini; trying again in 10 minutes"
                if (ready == 0) replyFailedAt = System.currentTimeMillis()
            } catch (e: Exception) {
                Log.w("Orbit", "Couldn't record the quick replies (will try again later)", e)
                replyFailedAt = System.currentTimeMillis()
                replyStatus = "Quick replies: couldn't record them (${e.message ?: e.javaClass.simpleName}); " +
                    "trying again in 10 minutes. Until then it chimes."
            } finally {
                preparingReplies = false
            }
        }
    }

    // One of the replies, picked at random, ready to play (24 kHz, 16-bit mono, the same as
    // Gemini's voice), or null if this voice has none recorded yet. It's played through the
    // conversation's own speaker (GeminiLive.sayNow), because the phone switches to call mode as the
    // conversation opens, and a separate player gets muted by that switch on some phones.
