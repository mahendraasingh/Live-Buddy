package com.example.companion2

import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// "Find my screen": Orbit looks around for your computer screen by itself, so nobody has to
// lean over the desk aiming it. It turns its head in steps across its range, takes a photo at
// each, and asks Gemini which photo shows the screen. Then it looks closer around that spot
// (finer steps, then up and down) the same way, and turns there. After that, it asks you in
// conversation whether it's right, and you can fine-tune by voice ("a bit left", "perfect").
//
// It searches with the back camera (Orbit faces you, so your screen is usually behind or beside
// it), or the front one if that's switched off in settings or the phone has no back camera.
//
// Needs the neck connected and a Gemini key. Takes about a minute (half that with the front camera).
class ScreenFinder(
    private val settings: Settings,
    private val neck: Neck,
    private val gemini: GeminiLive,
    private val backPhoto: ((ByteArray?) -> Unit) -> Unit  // one photo from the back camera
) {
    // Whether this search is using the back camera
    @Volatile private var usingBack = false
    @Volatile var busy = false
        private set

    // Searches on a background thread. `done` gets null when the screen was found (Orbit is
    // now pointing at it and the spot is saved), or the reason it couldn't.
    fun find(done: (String?) -> Unit) {
        if (busy) return
        if (!settings.neckOn || !neck.link.connected) return done("my neck isn't connected")
        val key = gemini.key()
        if (key.isBlank()) return done("I need a Gemini key for that")
        busy = true
        usingBack = settings.screenBackCamera
        thread(name = "find-screen") {
            try {
                val range = settings.panRange
                // 1. A wide look round: 7 photos across the whole range. With the back camera the
                //    screen is usually above it (Orbit sits on the desk), so it looks with its
                //    face tilted down (the back camera tilts up) first, then level: 14 photos.
                //    Hanging (GLaDOS mode), the screen is usually below it, so it's the other way:
                //    the camera in use looks down first.
                val tilts = searchTilts(settings.glados, usingBack, settings.tiltUp, settings.tiltDown)
                val step = 2f * range / 6f
                val rows = tilts.first
                val wide = rows.flatMap { tilt -> (0..6).map { -range + it * step to tilt } }
                val rough = pick(wide, key, "Which photo shows a computer screen or monitor? If several " +
                    "do, pick the one where it's biggest and nearest the middle.")
                    ?: return@thread done("I couldn't spot a screen anywhere I can turn to")
                // 2. A closer look around that spot, at the same height
                val near = listOf(-0.5f, -0.25f, 0f, 0.25f, 0.5f)
                    .map { (rough.first + it * step).coerceIn(-range, range) to rough.second }
                val side = pick(near, key, "Which photo shows the computer screen most squarely, " +
                    "closest to the middle of the photo from left to right?") ?: rough
                // 3. Up and down. Screens usually sit higher than Orbit: the front camera looks up
                // when the head tilts up; the back camera looks up when the head tilts down (all
                // the way down = the back camera at its highest).
                // Hanging, it's the other way round (the screen is usually below).
