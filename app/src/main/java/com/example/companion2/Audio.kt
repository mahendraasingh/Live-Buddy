package com.example.companion2

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.sqrt

// Listens to the microphone and keeps track of how loud it is.
// Records at 16,000 samples per second, the format Gemini Live expects.
class Microphone {
    @Volatile var level = 0f      // 0 = silent, 1 = loud
    @Volatile var onSound: ((ByteArray, Float) -> Unit)? = null  // each 50 ms of sound + loudness
    @Volatile private var worker: Thread? = null

    @SuppressLint("MissingPermission")  // only started after permission is granted
    fun start() {
        if (worker != null) return
        val newWorker = thread(start = false, name = "microphone") {
            val sampleRate = 16000
            val bufferSize = max(
                AudioRecord.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                ),
                sampleRate / 5  // at least 100 ms of sound
            )
            // VOICE_COMMUNICATION turns on the phone's echo cancelling where available
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION, sampleRate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferSize
            )
            val samples = ShortArray(sampleRate / 20)  // 50 ms of sound at a time
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                worker = null  // so a later start() can try again
                return@thread
            }

            // Ask for echo cancelling and noise reduction too, so Orbit's own voice
            // coming out of the speaker isn't mistaken for you
            val echoCanceller = if (AcousticEchoCanceler.isAvailable()) {
                AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null
            val noiseReducer = if (NoiseSuppressor.isAvailable()) {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            } else null

            recorder.startRecording()
            while (worker == Thread.currentThread()) {
                val count = recorder.read(samples, 0, samples.size)
                if (count > 0) {
                    var sum = 0.0
                    for (i in 0 until count) sum += samples[i].toDouble() * samples[i]
                    level = (sqrt(sum / count) / 3000.0).toFloat().coerceIn(0f, 1f)

                    // Raw sound as bytes (16-bit, little-endian), the format Gemini expects
                    val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
                    bytes.asShortBuffer().put(samples, 0, count)
                    onSound?.invoke(bytes.array(), level)
                }
            }
            recorder.stop()
            echoCanceller?.release()
            noiseReducer?.release()
            recorder.release()
        }
        worker = newWorker
        newWorker.start()
    }

    fun stop() {
        worker = null
        level = 0f
    }
}

// Plays Gemini's voice through the phone speaker.
// Gemini sends raw sound at 24,000 samples per second.
class Speaker(private val audio: AudioManager) {
    private val sampleRate = 24000
    private val audioThread = Executors.newSingleThreadExecutor()
    @Volatile private var track: AudioTrack? = null
    @Volatile private var framesWritten = 0L
    @Volatile private var lastBusy = 0L
    // Goes up every time playback is stopped, so sound queued before that is thrown away
    @Volatile private var generation = 0
    // Loudness of each 50 ms of queued sound: (frame where it ends, loudness 0..1)
    private val levels = java.util.ArrayDeque<Pair<Long, Float>>()

    // Call mode plays like a speakerphone call, so the phone's echo cancelling can remove
    // Orbit's own voice from the microphone. That's what lets you interrupt it.
    @Volatile private var callMode = false

    // Switching into (and out of) call mode can take a noticeable moment on some phones, so it's
    // done on the sound thread: never on the main thread, where it would make the eyes stutter.
