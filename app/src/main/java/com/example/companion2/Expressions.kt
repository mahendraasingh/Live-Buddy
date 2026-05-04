package com.example.companion2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

// ---------------------------------------------------------------------------------------------
// Expressions and idle moves: all of Orbit's little acts in one place.
//
// Want to add your own? Add an entry to MOVES (how it looks, moment by moment) and, if it
// should happen on its own while Orbit is idle, to IDLE_MOVES. See CONTRIBUTING.md.
// ---------------------------------------------------------------------------------------------

// Everything an expression can change for one moment. It starts from how the current mood looks
// (size, openness, brightness); each move nudges only what it needs.
class Pose(var grow: Float, var squint: Float, var glow: Float) {
    var look: Pair<Float, Float>? = null   // where to look (-1..1 each way), or null = as usual
    var tilt = 0f                          // whole-face tilt, degrees
    var smile = 0f                         // 0..1: the rings open into happy arches
    var wink = 0f                          // 0..1: the right eye closes
    var winkLeft = 0f                      // 0..1: the left eye closes
    var glitch = 0f                        // 0..1: the hologram flickers and jumps (a silly glitch)
    var sideBoost = 0f                     // the left eye bigger than the right
    var shakeX = 0f                        // quick wobble side to side (head shake)
    var shakeY = 0f                        // ...and up and down (nod)
    var spark: Triple<Float, Float, Float>? = null  // a little glowing dot: x, y (-1..1), brightness
    var neckPan = 0f                       // extra neck turn, degrees
    var neckTilt = 0f                      // extra neck tilt, degrees (+ = down)
}

// A move: given how far through it is (0..1), shape the pose
typealias Move = (progress: Float, pose: Pose) -> Unit

private fun move(block: Move): Move = block

private val TAU = 2f * PI.toFloat()
private fun swell(p: Float) = sin(p * PI.toFloat())       // 0 → 1 → 0
private fun wave(p: Float) = sin(p * 2f * TAU)            // two back-and-forths
private fun bump(p: Float, at: Float, width: Float) =      // a short blip centered on `at`
    (1f - abs(p - at) / width).coerceAtLeast(0f)
// Quick in, hold, quick out (0 → 1 … 1 → 0): `rise` and `fall` are the shares of the move
// spent getting there and back. Snappy changes read as expressions; slow ones look like fading.
private fun hold(p: Float, rise: Float = 0.1f, fall: Float = 0.15f): Float {
    val x = minOf(p / rise, (1f - p) / fall, 1f).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)  // smoothed at both ends
}

// How long some moves last, when not the usual EXPRESSION_MS
val MOVE_MS = mapOf("wink" to 650)

val MOVES: Map<String, Move> = mapOf(
    // ----- Expressions Gemini can choose while it talks (listed in EXPRESSIONS) -----
    "happy" to move { p, pose ->
        pose.squint = 0.75f
        pose.smile = 1f
        pose.neckTilt -= 6f * swell(p)          // perks up
    },
    "surprised" to move { p, pose ->
        pose.grow = 1.25f
        pose.squint = 1.1f
        pose.neckTilt -= 8f * swell(p)          // pulls back
    },
    // Wake word: "perk" on the first sound of its name ("Or…"), before it's sure, like a dog's
    // ears; "wake" once it's sure. Both quick to rise, so the eyes answer as you speak.
    "perk" to move { p, pose ->
        val k = hold(p, rise = 0.1f, fall = 0.45f)
        pose.grow *= 1f + 0.08f * k
        pose.glow *= 1f + 0.25f * k
        pose.neckTilt -= 3f * k
    },
    "wake" to move { p, pose ->
        val k = hold(p, rise = 0.06f, fall = 0.35f)
        pose.grow *= 1f + 0.1f * k
        pose.glow *= 1f + 0.2f * k
        pose.tilt = 8f * k
        pose.neckTilt -= 4f * k
    },
    "curious" to move { p, pose ->
        pose.tilt = 12f
        pose.sideBoost = 0.12f
        pose.neckPan += 6f * swell(p)
        pose.neckTilt -= 4f * swell(p)
    },
    "sad" to move { p, pose ->
        pose.squint = 0.6f
        pose.glow *= 0.75f
        pose.look = 0f to 0.6f
        pose.neckTilt += 14f * swell(p)         // droops
    },
    "nod" to move { p, pose ->
        pose.shakeY = 0.45f * wave(p)
        pose.neckTilt += 10f * wave(p)
    },
    "shake_head" to move { p, pose ->
        pose.shakeX = 0.6f * wave(p)
        pose.neckPan += 14f * wave(p)
    },
    "look_away" to move { p, pose ->
        pose.look = 0.9f to -0.2f
        pose.neckPan += 30f * swell(p)
    },
    // A quick, cheeky wink: snaps shut, holds a beat, opens, with a little head tilt
    "wink" to move { p, pose ->
        val w = hold(p, rise = 0.15f, fall = 0.35f)
        pose.wink = w
        pose.tilt = 5f * w
        pose.sideBoost = 0.05f * w   // the open eye opens a touch wider
    },

    // ----- Things it does by itself -----
    // Taking a photo: eyes wide, looking straight ahead
    "looking" to move { _, pose ->
        pose.grow = 1.15f
        pose.glow = 1f
        pose.look = 0f to 0f
    },
    // Taking a photo of the desk: eyes wide, looking down (the neck tilts down separately)
    "looking_down" to move { _, pose ->
        pose.grow = 1.1f
        pose.glow = 1f
        pose.look = 0f to 1f
    },
    // Looking at your computer screen: a glance toward the computer (direction set in settings)
    // Looking around for the computer screen: eyes wide and steady while it takes photos
    "searching" to move { _, pose ->
        pose.grow = 1.08f
        pose.squint = 0.95f
        pose.look = 0f to 0f
    },
    // Looking at the screen with its own camera: the head turns there (Neck); eyes wide, ahead
    "looking_screen" to move { _, pose ->
        pose.grow = 1.1f
        pose.glow = 1f
        pose.look = 0f to 0f
    },
    "looking_screen_left" to move { p, pose -> lookAtScreen(p, pose, -1f) },
    "looking_screen_right" to move { p, pose -> lookAtScreen(p, pose, 1f) },
    // A reminder or timer: the rings pulse
    "alert" to move { p, pose ->
        pose.grow = 1f + 0.14f * abs(sin(p * 3f * PI.toFloat()))
        pose.glow = 1.15f
        pose.neckTilt -= 5f * swell(p)
    },
    // Jumped at a noise
    "startled" to move { p, pose ->
        pose.grow = 1.3f
        pose.squint = 1.15f
        pose.look = 0f to -0.15f
        pose.neckTilt -= 10f * swell(p)
    },
    // A big yawn: eyes squeeze, the head tips back, then they open drowsily
    "yawn" to move { p, pose ->
        pose.squint = if (p < 0.6f) 0.22f else 0.22f + (p - 0.6f) / 0.4f * 0.15f
        pose.grow = 1f + 0.12f * swell(p)
        pose.look = 0f to -0.3f * swell(p)
        pose.neckTilt -= 7f * swell(p)
    },
    // You're back! A glance away… a double-take… then a happy smile
    "double_take" to move { p, pose ->
        when {
            p < 0.25f -> {}
            p < 0.4f -> {
                pose.look = 0.7f to 0.1f
                pose.neckPan += 15f
            }
            p < 0.55f -> {
                pose.grow = 1.3f
                pose.squint = 1.15f
            }
            else -> {
                pose.squint = 0.75f
                pose.smile = 1f
            }
        }
    },
    // Lost in thought about its hobby: gazing up and away
    "daydream" to move { p, pose ->
        pose.squint = 0.85f
        pose.glow *= 0.85f
        pose.look = -0.5f to -0.6f
        pose.neckPan -= 12f * swell(p)
        pose.neckTilt -= 8f * swell(p)
    },
    // Its very first wake-up: eyes flutter open, look around in wonder, then at you
    "hatch" to move { p, pose ->
        pose.glow = (0.3f + p * 1.4f).coerceAtMost(1f)
        pose.squint = when {
            p < 0.25f -> 0.04f
            p < 0.32f -> 0.45f
            p < 0.4f -> 0.08f
            p < 0.6f -> 0.08f + (p - 0.4f) / 0.2f
            else -> 1.05f
        }
        if (p > 0.4f) pose.grow = 1.08f
        when {
            p < 0.6f -> { pose.look = 0f to 0f }
            p < 0.72f -> { pose.look = -0.7f to 0f }
            p < 0.84f -> { pose.look = 0.7f to 0f }
            else -> { pose.tilt = 10f }
        }
    },

    // ----- Reactions to you (petting, hand gestures, focus) -----
    // Stroked across the eyes: they close happily (with a purr)
