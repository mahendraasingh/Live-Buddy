package com.example.companion2

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.random.Random
import kotlin.concurrent.thread

// The Bluetooth names of the neck's ESP32 (must match neck/orbit_neck.ino)
val NECK_SERVICE: UUID = UUID.fromString("4f726269-742d-4e65-636b-000000000001")
val NECK_COMMAND: UUID = UUID.fromString("4f726269-742d-4e65-636b-000000000002")
val NECK_VERSION: UUID = UUID.fromString("4f726269-742d-4e65-636b-000000000003")
val NECK_UPDATE: UUID = UUID.fromString("4f726269-742d-4e65-636b-000000000004")

// The neck firmware that comes inside the app (app/src/main/assets), for updates over Bluetooth
const val NECK_FIRMWARE_FILE = "orbit_neck.bin"

// Roughly how far the front camera sees, from the middle of the picture to its edge (degrees).
// Used to turn "you're over there in the picture" into "turn this far".
private const val HALF_VIEW_X = 35f
private const val HALF_VIEW_Y = 26f

// The neck: a pan/tilt stand the phone sits on. This works out where the head should point
// (following your face, acting out moods and expressions) and hands it to NeckLink, which
// sends it to the ESP32. With no neck connected it still works out the moves, which the Neck
// tab (and the optional readout on the eyes) show, so it can be tuned before the hardware exists.
//
// The eyes lead and the head follows: small movements are left to the eyes, and the head
// only turns once you're clearly off to one side, like a person would.
class Neck(
    private val settings: Settings,
    private val tracker: FaceTracker,
    private val gemini: GeminiLive,
    val link: NeckLink
) {
    // Which way a voice comes from (a test for now: Settings → Neck)
    val voice = VoiceDirection()
    // Where the head points, in degrees from straight ahead.
    // + turn = the way the eyes move when they look right on screen; + tilt = down.
    @Volatile var pan = 0f
        private set
    @Volatile var tilt = 0f
        private set
    @Volatile var mood = Mood.IDLE     // set by the eyes each moment
    @Volatile var holdStill = false    // Neck tab: point straight ahead while adjusting
    @Volatile var privacy = false      // privacy sleep (turn away) rather than ordinary sleep
    @Volatile var musicBob = 0f        // 0..1 pulse on each beat when music is playing (set by Face)
    @Volatile var musicSway = 0f       // -1..1 over each pair of beats, to sway side to side (set by Face)
    @Volatile var manualAim: Pair<Float, Float>? = null  // Neck tab: aiming at the screen by hand
    // What the head is doing right now, in words (shown in Settings → Device → Status)
    @Volatile var doing = ""
        private set
    fun seesYou() = tracker.seesFace()

    // Where the person is, in words, for Gemini (from face tracking; no photo)
    fun whereAreThey(): String {
        if (tracker.seesFace()) {
            val x = tracker.rawX
            val side = when {
                abs(x) < 0.25f -> "right in front of you"
                x < 0f -> "in view, a little off to one side"
                else -> "in view, a little off to the other side"
            }
            return "Yes: you can see a face right now, $side."
        }
        if (tracker.lastSeen == 0L) return "No: you can't see anyone right now, and haven't since you started."
        val seconds = (System.currentTimeMillis() - tracker.lastSeen) / 1000
        val ago = if (seconds < 90) "$seconds seconds ago" else "${seconds / 60} minutes ago"
        return "No: you can't see anyone right now (you last saw a face $ago)."
    }

    // The head's pose without expressions, eased toward wherever it's aiming
    private var aimPan = 0f
    private var aimTilt = 0f
    private var panSpeed = 0f   // how fast the head is turning (for smooth starts and stops)
    private var tiltSpeed = 0f
    // Following you: where the head has decided to point, and since when you've been off to one side
    private var followPan = 0f
    private var followTilt = 0f
    private var wasFollowing = false
    private var wanderPan = 0f
    private var wanderTilt = 0f
    private var nextWander = 0L
    private var lastSent = ""
    // Lost sight of you: where the head was then, and which side of the picture you were last on
    private var lastFaceX = 0f
    private var lostPan = 0f
    private var lostTilt = 0f
    private var seeing = false
    // The mood a moment ago, and since when it's been this one (for quick moves into sleep)
    private var lastMood = Mood.IDLE
    private var moodSince = 0L
    // "Look to your left": where you asked it to look, held for a while
    @Volatile private var voiceAim: Pair<Float, Float>? = null
    // "Face me" when it can't see you: a search, first the way you were last seen, then across
    @Volatile private var searchUntil = 0L
    private var searchStart = 0L
    private var searchFrom = 0f
    private var searchDir = 1f
    @Volatile private var voiceAimUntil = 0L
    private var lastSentAt = 0L

    // Called about 30 times a second; dt is the seconds since the last call
    fun step(dt: Float) {
        val now = System.currentTimeMillis()
        val range = settings.panRange
        if (mood != lastMood) {
            lastMood = mood
            moodSince = now
        }
        // Falling asleep or dozing off: the head goes down quickly but smoothly (about 2 seconds),
        // then the sleepy slow drift takes over
        val settling = ((now - moodSince - 2500L) / 2000f).coerceIn(0f, 1f)
        if (voiceAim != null && (now > voiceAimUntil || mood == Mood.ASLEEP || mood == Mood.DOZING)) voiceAim = null
        // Just lost sight of you: remember where the head was
        val sees = tracker.seesFace()
        if (seeing && !sees) {
            lostPan = aimPan
            lostTilt = aimTilt
        }
        seeing = sees
        val sinceFace = now - tracker.lastSeen
        // Its own unhurried moves (lost you, scanning, wandering, dozing) are speed- and
        // acceleration-limited, so the head drifts there like a relaxed animal, never snaps
        gentle = false
        // Where to aim, and how quickly to get there (per second)
        val (targetPan, targetTilt, rate) = when {
            holdStill -> { doing = "holding straight ahead"; Triple(0f, 0f, 2f) }
            manualAim != null -> { doing = "aiming by hand"; Triple(manualAim!!.first, manualAim!!.second, 3f) }
            // Looking at the computer screen: turn to where you showed it the screen
            gemini.expression()?.first == "looking_screen" -> {
                doing = "looking at your screen"
                Triple(settings.screenPan, settings.screenTilt, 4f)
            }
            // Looking at the desk for a photo: tilt right down, quickly
            gemini.expression()?.first == "looking_down" -> { doing = "looking down at the desk"; Triple(aimPan, settings.tiltDown, 4f) }
            // Privacy sleep: turned away and looking down, so it's clearly not watching
            mood == Mood.ASLEEP && privacy -> { doing = "privacy: turned away"; gentle = true; Triple(range * 0.6f, settings.tiltDown, 1.6f) }
            // Ordinary sleep: head gently bowed and breathing (a slow nod every 5 seconds, with
            // the eyes), drifting sleepily toward you if you're there, like a dozing pet
            mood == Mood.ASLEEP -> {
                doing = "asleep"
                gentle = true
                val breath = sin((now % 5000L) / 5000f * 2f * PI.toFloat())
                val toward = if (tracker.seesFace()) aimPan + beyond(tracker.rawX, 0.2f) * HALF_VIEW_X * 0.25f else aimPan * 0.7f
                Triple(toward, settings.tiltDown * 0.3f + 1.5f * breath, lerp(1.4f, 0.4f, settling))
            }
            // Dozing: head low, drifting very slowly (like the eyes)
            mood == Mood.DOZING -> {
                doing = "dozing"
                gentle = true
                val t = (now % 10_000_000L) / 1000f
                Triple(sin(t * 0.05f) * range * 0.4f, settings.tiltDown * 0.5f, lerp(1.2f, 0.5f, settling))
            }
            // Asked to look somewhere ("look to your left"): hold there for a while
            voiceAim != null -> { doing = "looking where you asked"; Triple(voiceAim!!.first, voiceAim!!.second, 2.5f) }
            // Looking for you ("face me", but you're out of view): first a bit further the way you
            // were last seen, then a slow sweep across to the other side
            now < searchUntil && !tracker.seesFace() -> {
                doing = "looking for you"
                val t = (now - searchStart) / 1000f
                val first = (searchFrom + searchDir * 25f).coerceIn(-range, range)
                val pan = if (t < 2f) first else first + (-searchDir * range - first) * ((t - 2f) / 7f).coerceAtMost(1f)
                Triple(pan, 0f, 1.6f)
            }
            // It sees you: watch you, like a dog does. See watch().
            tracker.seesFace() -> watch(now, range)
            // Just lost you (you turned away, or moved fast): wait a moment, then look the way you went
            tracker.lastSeen != 0L && sinceFace < 2500 -> {
                doing = "lost you a moment ago: waiting"
                gentle = true
                Triple(lostPan, lostTilt, 1.5f)
            }
            tracker.lastSeen != 0L && sinceFace < 7000 && abs(lastFaceX) > 0.25f -> {
                doing = "looking the way you went"
                gentle = true
                Triple((lostPan + sign(lastFaceX) * 25f).coerceIn(-range, range), lostTilt, 1.4f)
            }
            // Something moved where it can't see a face: turn to look
            now - tracker.motionAt < 2500 && sinceFace > 1500 -> {
                if (tracker.motionAt != motionSeen) {
                    motionSeen = tracker.motionAt
                    val (pastPan, pastTilt) = aimAt(tracker.motionAt - 150)
                    motionPan = (pastPan + tracker.motionX * HALF_VIEW_X * 0.8f).coerceIn(-range, range)
                    motionTilt = (pastTilt + tracker.motionY * HALF_VIEW_Y * 0.6f).coerceIn(-settings.tiltUp, settings.tiltDown)
                }
                doing = "something moved: having a look"
                gentle = true
                Triple(motionPan, motionTilt, 2f)
            }
            // Gone for a while: scan the room now and then (more often in a conversation, since
            // they're talking to it; rarely once they've been gone a long time), and in between
            // do its own thing
            else -> {
                gentle = true
                scanOrWander(now, range, sinceFace)
            }
        }
        wasFollowing = tracker.seesFace() && targetPan == followPan && targetTilt == followTilt
        // Glide there on a spring with no overshoot: eases in, eases out, like a real head turning
        // (rate 3 ≈ settled in 0.8 s)
        val step = dt.coerceAtMost(0.05f)
        val w = 2f * rate
        val maxSpeed = if (gentle) 30f else 220f      // degrees per second
        val maxAccel = (if (gentle) 90f else 1500f) * step
        panSpeed += ((w * w * (targetPan - aimPan) - 2f * w * panSpeed) * step).coerceIn(-maxAccel, maxAccel)
        tiltSpeed += ((w * w * (targetTilt - aimTilt) - 2f * w * tiltSpeed) * step).coerceIn(-maxAccel, maxAccel)
        panSpeed = panSpeed.coerceIn(-maxSpeed, maxSpeed)
        tiltSpeed = tiltSpeed.coerceIn(-maxSpeed, maxSpeed)
        aimPan = (aimPan + panSpeed * step).coerceIn(-range, range)
        aimTilt = (aimTilt + tiltSpeed * step).coerceIn(-settings.tiltUp, settings.tiltDown)

        // Moods and expressions add a gesture on top
        var gesturePan = 0f
        var gestureTilt = 0f
        if (!holdStill && manualAim == null) {
            gestureTilt -= 4f * musicBob  // a little nod to the beat
            gesturePan += 7f * musicSway  // ...and a sway, like dancing
            // Thinking: only the eyes glance up (see Face); the head stays on you
            if (mood == Mood.SPEAKING) gestureTilt -= 3f * gemini.voiceLevel()  // bob with the voice
            // Listening: the head lifts a little, attentive. After its name, this eases in along
            // the same half-second glide as the eyes, so head and eyes move as one.
            if (mood == Mood.LISTENING || mood == Mood.HEARING) gestureTilt -= 2.5f * gemini.listeningGlide(now)
            // Expressions and idle moves move the head too (see Expressions.kt)
            val latest = gemini.expression()
            val shown = when {
                mood == Mood.ASLEEP -> null
                mood == Mood.DOZING && latest?.first != "yawn" -> null
                else -> latest
            }
            if (shown != null) {
                val pose = Pose(1f, 1f, 1f)
                MOVES[shown.first]?.invoke(shown.second, pose)
                gesturePan += pose.neckPan
                gestureTilt += pose.neckTilt
            }
        }
        pan = (aimPan + gesturePan).coerceIn(-range, range)
        tilt = (aimTilt + gestureTilt).coerceIn(-settings.tiltUp, settings.tiltDown)
        // Remember where the head really pointed, gestures included (thinking, talking, nods): the
        // camera rides on the head, so that's what each picture was taken from. Remembering only the
        // base pose made every gesture look like you'd moved, and it kept "re-centring" back and
        // forth during conversations.
        remember(now)

        if (settings.neckOn) send(now)
    }

    // ---- Watching you, like a dog ----
    //
    // Near (your face looks big): it keeps you centred, with small smooth corrections, and only
    // glances away now and then. Far away: it keeps a looser eye on you and does its own thing more.
    // Each new camera sighting is used once. The camera's picture is a moment old, so the
    // correction is worked out from where the head was when the picture was taken (no overshoot).

    private var centering = false
    private var gentle = false
    private var scanFrom = 0f
    private var lastDetection = -1
    private var glanceUntil = 0L
    private var nextGlance = 0L
    private var glancePan = 0f
    private var glanceTilt = 0f
    private var motionSeen = 0L
    private var motionPan = 0f
    private var motionTilt = 0f
    private var scanStart = 0L
    private var nextScan = 0L
    private var scanDir = 1f
    // Where the head has been over the last second (for the camera's delay)
    private val pastTime = LongArray(40)
    private val pastPan = FloatArray(40)
    private val pastTilt = FloatArray(40)
    private var pastIndex = 0

    private fun remember(now: Long) {
        pastIndex = (pastIndex + 1) % pastTime.size
        pastTime[pastIndex] = now
        pastPan[pastIndex] = pan
        pastTilt[pastIndex] = tilt
    }

    // Where the head was pointing at time t (the nearest remembered moment)
    private fun aimAt(t: Long): Pair<Float, Float> {
        var best = pastIndex
        var bestGap = Long.MAX_VALUE
        for (i in pastTime.indices) {
            if (pastTime[i] == 0L) continue
            val gap = abs(pastTime[i] - t)
            if (gap < bestGap) {
                bestGap = gap
                best = i
            }
        }
        return if (pastTime[best] == 0L) aimPan to aimTilt else pastPan[best] to pastTilt[best]
    }

    private fun watch(now: Long, range: Float): Triple<Float, Float, Float> {
        if (!wasFollowing) {  // just found you: start from where the head already is
            followPan = aimPan
            followTilt = aimTilt
            centering = false
            nextGlance = now + Random.nextLong(30_000, 90_000)
        }
        lastFaceX = tracker.rawX
        val near = tracker.size > 0.07f  // within about a metre and a half
        val talking = mood != Mood.IDLE
        // How far off-centre before it re-centres you, and how close to the middle it stops
        val enter = settings.watchZone * (if (near || talking) 1f else 2.5f)
        val exit = enter * 0.4f
        // A fresh sighting, used once (but not while the head is swinging fast: that picture is
        // blurred and a moment out of date, so it would only cause an overshoot)
        if (tracker.detections != lastDetection && abs(panSpeed) < 60f && abs(tiltSpeed) < 60f) {
            lastDetection = tracker.detections
            val offX = abs(tracker.rawX)
            val offY = abs(tracker.rawY)
            if (!centering && (offX > enter || offY > enter * 1.3f)) centering = true
            if (centering && offX < exit && offY < exit * 1.3f) centering = false
            if (centering) {
                val (thenPan, thenTilt) = aimAt(now - 150)
                val goalPan = thenPan + tracker.rawX * HALF_VIEW_X
                val goalTilt = thenTilt + tracker.rawY * HALF_VIEW_Y
                followPan = (followPan + (goalPan - followPan) * 0.8f).coerceIn(-range, range)
                followTilt = (followTilt + (goalTilt - followTilt) * 0.8f).coerceIn(-settings.tiltUp, settings.tiltDown)
            }
        }
        // Now and then it glances away on its own (not mid-conversation): rarely when you're
        // close, more often when you're far off
        if (!talking && now >= nextGlance && glanceUntil < now) {
            glanceUntil = now + Random.nextLong(1800, 3500)
            val side = if (Random.nextBoolean()) 1f else -1f
            glancePan = (aimPan + side * Random.nextDouble(15.0, 30.0).toFloat()).coerceIn(-range, range)
            glanceTilt = (aimTilt + (Random.nextFloat() - 0.6f) * 8f).coerceIn(-settings.tiltUp, settings.tiltDown)
            nextGlance = glanceUntil + if (near) Random.nextLong(45_000, 120_000) else Random.nextLong(12_000, 30_000)
        }
        if (now < glanceUntil && !talking) {
            doing = "glancing about (it'll look back at you)"
            return Triple(glancePan, glanceTilt, 2f)
        }
        val side = (tracker.rawX * 100).toInt()
        doing = (if (near) "watching you" else "keeping an eye on you (you're far off)") +
            " · ${abs(side)} % ${if (side < 0) "left" else "right"} of centre" + if (centering) " · re-centring" else ""
        return Triple(followPan, followTilt, 4.5f * settings.neckFollow)
    }

    private fun scanOrWander(now: Long, range: Float, sinceFace: Long): Triple<Float, Float, Float> {
        val talking = mood != Mood.IDLE
        val longGone = tracker.lastSeen == 0L || sinceFace > 5 * 60_000
        if (nextScan == 0L) nextScan = now + 3000
        if (now >= nextScan && scanStart < nextScan) {
            scanStart = now
            scanFrom = aimPan
            scanDir = if (lastFaceX < 0f) -1f else 1f
            nextScan = now + 11_000 + when {
                talking -> Random.nextLong(5000, 9000)
                longGone -> Random.nextLong(100_000, 140_000)
                else -> Random.nextLong(25_000, 45_000)
            }
        }
        val t = (now - scanStart) / 1000f
        if (scanStart != 0L && t < 11f) {
            // A slow look round: from where it's pointing out to the side you were last seen on
            // (4 s), then across to the other side (7 s), easing in and out of each
            doing = "scanning the room for you"
            val edge = range * 0.9f
            val pan = if (t < 4f) {
                val f = (1f - cos(PI.toFloat() * t / 4f)) / 2f
                scanFrom + (scanDir * edge - scanFrom) * f
            } else {
                val f = (1f - cos(PI.toFloat() * (t - 4f) / 7f)) / 2f
                scanDir * edge * (1f - 2f * f)
            }
            return Triple(pan, -3f, 3f)
