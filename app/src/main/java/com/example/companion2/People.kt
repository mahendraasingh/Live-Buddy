package com.example.companion2

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

// Knowing who's who, entirely on the phone. When it meets someone ("Orby, this is Sarah"),
// it turns a few pictures of their face into a "fingerprint": a list of numbers from Google's
// free MediaPipe image model (about 4 MB, downloaded the first time). Later, when a face
// appears, it compares fingerprints to say who it is. No photos are kept, only the numbers,
// and nothing leaves the phone. It's good at telling a household apart, not a security system.
const val FACE_MODEL_URL =
    "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/latest/mobilenet_v3_small.tflite"

class People(private val context: Context, private val settings: Settings) {
    @Volatile var status = "Off"
    @Volatile var current: String? = null      // who it thinks is in front of it right now
        private set
    @Volatile var currentAt = 0L
        private set
    @Volatile private var embedder: ImageEmbedder? = null
    @Volatile private var preparing = false
    // Meeting someone: their name, and the fingerprints collected so far
    @Volatile var meeting: String? = null
        private set
    private val samples = mutableListOf<FloatArray>()
    @Volatile var onMet: ((String, Boolean) -> Unit)? = null  // (name, it worked)

    val ready get() = embedder != null

    fun prepare() {
        if (embedder != null || preparing) return
        preparing = true
        thread(name = "people-setup") {
            try {
                status = "Downloading the face model (about 4 MB)…"
                val file = Models.get(File(context.filesDir, "models"), "face_embedder.tflite", FACE_MODEL_URL) {
                    status = "Downloading the face model… $it%"
                }
                val options = ImageEmbedder.ImageEmbedderOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetBuffer(Models.map(file)).build())
                    .setRunningMode(RunningMode.IMAGE)
                    .setL2Normalize(true)
                    .build()
                embedder = ImageEmbedder.createFromOptions(context, options)
                status = "Ready"
            } catch (e: Exception) {
                Log.e("Orbit", "Face model setup failed", e)
                status = "Couldn't set it up: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                preparing = false
            }
        }
    }

    // Starts meeting someone: the next few looks at the face in front of it are remembered
    fun meet(name: String) {
        samples.clear()
        meeting = name.trim().ifBlank { return }
    }

    // True when it wants a face picture (meeting someone, or not sure who's there)
    fun wantsLook(now: Long) = ready && (meeting != null || (now - currentAt > 15_000 && known().isNotEmpty()))

    // Someone just arrived: forget who was here, and look again straight away
    fun refresh() {
        current = null
        currentAt = 0L
    }

    // Gets an upright camera picture and where the face is in it
