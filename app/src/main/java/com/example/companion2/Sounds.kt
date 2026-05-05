package com.example.companion2

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

// Orbit's own little sounds, all made in code when the app starts (no audio files), so they
// share one soft, glassy character that matches the holographic eyes.
//
// Its sound signature: three notes, up a fifth then down a third (G, D, B). Start-up plays all
// three, waking and starting to listen use the first two, ending a conversation steps back
// down, and chimes and timers ring them as bells, so everything sounds like the same Orbit.
private val MOTIF = floatArrayOf(784f, 1174.7f, 987.8f)
enum class Sound {
    WHOOSH,   // start-up: the moon swooshing round its orbit and settling
    CHIRP,    // waking up
    LISTEN,   // a conversation opens
    END,      // a conversation closes
    THINK,    // a faint shimmer while it thinks
    SIGH,     // falling asleep
    YAWN,     // dozing off
    CHIME,    // a reminder is due
    TIMER,    // a timer is done
    STARTLE,  // a sudden loud noise
    BLIP,     // a double-take when you come back
    SNEEZE,   // ah… ah… choo!
    HICCUP,   // hic!
    STRETCH,  // a little squeaky stretch
    TWINKLE,  // a firefly appears
    PURR      // being petted
}

class Sounds(private val settings: Settings) {
    private val rate = 44100
    private val handler = Handler(Looper.getMainLooper())
    private val random = java.util.Random(7)
    private val clips: Map<Sound, ShortArray> = Sound.entries.associateWith { make(it) }
    // After a "shh": only reminders and timers make a sound until then (ms)
    @Volatile var hushedUntil = 0L

    // When it last answered its name out loud ("Yes?"): the listening chime then stays quiet
    @Volatile var repliedAt = 0L

    // When it last made a sound (so it doesn't jump at its own chimes)
    @Volatile var lastPlayedAt = 0L
        private set

    // Partials (frequency ratio to strength): glass is pure and bright; bell is a little metallic
    private val glass get() = listOf(1f to 1f, 2f to 0.2f, 3f to 0.06f)
    private val bell get() = listOf(1f to 1f, 2f to 0.35f, 2.76f to 0.25f, 5.4f to 0.08f)

    // volume: 0..1 on top of the volume chosen in settings
    fun play(sound: Sound, volume: Float = 1f) {
        if (!settings.soundsOn) return
        if (System.currentTimeMillis() < hushedUntil && sound != Sound.CHIME && sound != Sound.TIMER) return
        val data = clips[sound] ?: return
        lastPlayedAt = System.currentTimeMillis() + data.size * 1000L / rate
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(data.size * 2)
                .build()
            track.write(data, 0, data.size)
            track.setVolume((settings.soundVolume * volume).coerceIn(0f, 1f))
            track.play()
            handler.postDelayed({ track.release() }, data.size * 1000L / rate + 300)
        } catch (e: Exception) {
            Log.w("Orbit", "Couldn't play a sound", e)
        }
    }

    private fun make(sound: Sound): ShortArray = when (sound) {
        Sound.WHOOSH -> build(1.6f) {
            // A soft breath of air as the moon swings round: low and gentle, more felt than heard
            noise(it, 0f, 1.5f, amp = 0.22f,
                cutoff = { t -> if (t < 0.45f) 200f + 900f * (t / 0.45f) else 1100f - 750f * ((t - 0.45f) / 0.55f) },
                shape = { t -> sin(PI.toFloat() * t).pow(2f) })
            // ...then the signature, very softly, as the two settle into eyes
            MOTIF.forEachIndexed { i, f ->
                tone(it, 0.85f + i * 0.14f, 0.6f, f, f, 0.03f, tau = 0.35f, partials = bell, attack = 0.02f)
            }
        }
        Sound.CHIRP -> build(0.45f) {  // the first two notes, bright and quick
            tone(it, 0f, 0.14f, MOTIF[0], MOTIF[0] * 1.08f, 0.22f, tau = 0.08f)
            tone(it, 0.1f, 0.25f, MOTIF[1], MOTIF[1] * 1.04f, 0.2f, tau = 0.1f)
        }
        // Listening: a glide up the first two notes; ending: back down the last two
        Sound.LISTEN -> build(0.25f) { tone(it, 0f, 0.2f, MOTIF[0], MOTIF[1], 0.2f, tau = 0.1f) }
        Sound.END -> build(0.3f) { tone(it, 0f, 0.25f, MOTIF[2], MOTIF[0], 0.18f, tau = 0.12f) }
        Sound.THINK -> build(0.9f) {
            listOf(2093f, 2637f, 3136f).forEachIndexed { i, f ->
                tone(it, i * 0.09f, 0.6f, f, f, 0.05f, tau = 0.3f, partials = bell)
            }
        }
        Sound.SIGH -> build(1.5f) {
            noise(it, 0f, 1.4f, amp = 0.2f,
                cutoff = { t -> 1400f - 1100f * t },
                shape = { t -> if (t < 0.25f) t / 0.25f else 1f - (t - 0.25f) / 0.75f })
            tone(it, 0.05f, 1.2f, 520f, 260f, 0.06f, tau = 0.6f)
        }
        Sound.YAWN -> build(1.5f) {
            tone(it, 0f, 0.5f, 300f, 480f, 0.08f, tau = 1f, attack = 0.15f)
            tone(it, 0.45f, 0.95f, 480f, 260f, 0.08f, tau = 0.5f, attack = 0.05f)
            noise(it, 0.1f, 1.2f, amp = 0.08f, cutoff = { t -> 900f - 500f * t },
                shape = { t -> sin(PI.toFloat() * t) })
        }
        Sound.CHIME -> build(2f) {  // a reminder: the signature as soft bells
