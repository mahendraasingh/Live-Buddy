package com.example.companion2

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

// A small model trained just for Orbit's own name ("Orbit", "Orby", "Or-bee"), built with
// openWakeWord's method. Unlike the speech recognizer, it doesn't wait for a whole word to be
// "transcribed": every 80 ms it scores the last 1.3 s of sound, so it fires the moment the
// name ends. Runs entirely on the phone (three small ONNX models, about 3 MB, in the app).
//
// The steps, every 80 ms:
//   sound -> mel spectrogram (how loud each pitch band is, 8 new frames)
//         -> speech embedding (96 numbers describing the last 0.76 s)
//         -> Orbit model (looks at the last 16 embeddings: one score from 0 to 1)
class OrbitEar(context: Context) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) }
    private val melModel = load(context, "wake/melspectrogram.onnx")
    private val embedModel = load(context, "wake/embedding_model.onnx")
    private val wakeModel = load(context, "wake/orbit.onnx")

    private val sound = ShortArray(CHUNK + MEL_CONTEXT)    // this chunk plus a little before it
    private var filled = MEL_CONTEXT                         // where new sound goes in `sound`
    private val mel = ArrayDeque<FloatArray>()               // newest mel frames (32 bands each)
    private val embeddings = ArrayDeque<FloatArray>()        // newest embeddings (96 numbers each)

    // Feed it 16 kHz, 16-bit mono sound (any length). Returns the newest score (0 to 1), or
    // null if there wasn't enough new sound to score yet.
    fun accept(pcm: ByteArray): Float? {
        val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        var score: Float? = null
        while (samples.hasRemaining()) {
            val n = minOf(samples.remaining(), sound.size - filled)
            samples.get(sound, filled, n)
            filled += n
            if (filled == sound.size) {
                score = step() ?: score
                // Keep the end of this chunk as the start of the next (the spectrogram overlaps)
                System.arraycopy(sound, CHUNK, sound, 0, MEL_CONTEXT)
                filled = MEL_CONTEXT
            }
        }
        return score
    }

    // Forget what it's heard (after it wakes, so the same "Orbit" can't wake it twice)
    fun reset() {
        mel.clear()
        embeddings.clear()
