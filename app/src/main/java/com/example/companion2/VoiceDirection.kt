package com.example.companion2

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

// Which way a voice comes from, using the phone's microphones at its two ends (with the phone
// on its side, they're left and right, about 15 cm apart). Sound reaches the nearer microphone
// up to half a millisecond sooner; that delay gives the direction. For now this is a test
// (Settings → Device → Neck): it shows whether this phone records real stereo, and which way
// it thinks you are. If it works well, the head can turn toward whoever says "Orby".
@SuppressLint("MissingPermission")  // only started after the microphone permission is granted
class VoiceDirection {
    @Volatile var running = false
        private set
    @Volatile var direction = 0f      // the latest confident estimate: -1 = far left .. 1 = far right
        private set
    @Volatile var directionAt = 0L    // when it last heard a voice clearly enough to tell
        private set
    @Volatile var level = 0f          // how loud it is (0..1)
        private set
    @Volatile var stereo: Boolean? = null  // null = not sure yet, false = both sides identical
        private set
    @Volatile var status = ""
        private set
    @Volatile var flip = false        // swap left and right (which end is which depends on the phone)
    var onStart: (() -> Unit)? = null  // pauses the usual microphone (only one recording at a time)
    var onStop: (() -> Unit)? = null
    @Volatile private var worker: Thread? = null

    fun start() {
        if (running) return
        running = true
        stereo = null
        onStart?.invoke()
        worker = thread(name = "voice-direction") {
            try {
                listen()
            } catch (e: Exception) {
                Log.w("Orbit", "Voice direction failed", e)
                status = "Couldn't record: ${e.message}"
            }
            running = false
            onStop?.invoke()
        }
    }

    fun stop() {
        running = false
    }

    private fun listen() {
        val rate = 48000
        val chunk = 4800  // 100 ms
        // The least-processed recording first (processing can blur the timing between sides)
        val sources = listOf(
            MediaRecorder.AudioSource.UNPROCESSED to "unprocessed",
            MediaRecorder.AudioSource.CAMCORDER to "camcorder",
            MediaRecorder.AudioSource.MIC to "mic"
        )
        var recorder: AudioRecord? = null
        var used = ""
        for ((source, name) in sources) {
            val size = max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT), chunk * 8)
            val r = try {
                AudioRecord(source, rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT, size)
            } catch (e: Exception) {
                null
            }
            if (r != null && r.state == AudioRecord.STATE_INITIALIZED && r.channelCount == 2) {
                recorder = r
                used = name
                break
            }
            r?.release()
        }
        if (recorder == null) {
            status = "This phone won't record in stereo"
            stereo = false
            return
        }
        status = "Listening (stereo, $used)…"
        val samples = ShortArray(chunk * 2)
        val n = 8192  // FFT size (100 ms padded)
        val left = DoubleArray(n)
        val right = DoubleArray(n)
        val leftIm = DoubleArray(n)
        val rightIm = DoubleArray(n)
        val maxLag = 26  // 15 cm at the speed of sound is about 21 samples at 48 kHz, plus a margin
        var noise = 0.01
        var identical = 0
        var different = 0
        recorder.startRecording()
        try {
            while (running) {
                var got = 0
                while (got < samples.size && running) {
                    val c = recorder.read(samples, got, samples.size - got)
                    if (c <= 0) break
                    got += c
                }
                if (got < samples.size) continue
                // Split into left/right, emphasising the higher sounds (they give sharper timing)
                var energy = 0.0
                var diff = 0.0
                var lastL = 0.0
                var lastR = 0.0
                for (i in 0 until n) {
                    if (i < chunk) {
                        val l = samples[2 * i] / 32768.0
                        val r = samples[2 * i + 1] / 32768.0
                        left[i] = l - 0.95 * lastL
                        right[i] = r - 0.95 * lastR
                        lastL = l
                        lastR = r
                        energy += l * l + r * r
                        diff += (l - r) * (l - r)
