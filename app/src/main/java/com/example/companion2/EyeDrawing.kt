package com.example.companion2

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

// The size everything about the eyes is measured from: the screen height, but limited by the
// width so both eyes still fit if the screen is ever upright (Android 16 can ignore landscape
// on tablets and foldables)
fun DrawScope.eyeBase() = minOf(size.height, size.width * 0.76f)

// One eye's outline for a single frame: center, width and height. `sweep` is how much of the
// ring is drawn, in degrees, centered on the top: 360 = a full ring, about 160 = a happy arch.
data class EyeShape(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val sweep: Float = 360f
) {
    val whole get() = sweep >= 359.5f
    val startAngle get() = 270f - sweep / 2f  // 270 = straight up
}

// Draws one eye's ring. dx/dy shift it; grow makes it bigger (or smaller if negative).
fun DrawScope.ring(
    eye: EyeShape,
    color: Color,
    width: Float,
    alpha: Float,
    dx: Float = 0f,
    dy: Float = 0f,
    grow: Float = 0f,
    blend: BlendMode = BlendMode.Plus  // Plus adds light, like overlapping projectors
) {
    val w = max(eye.width + 2f * grow, 1f)
    val h = max(eye.height + 2f * grow, 1f)
    val topLeft = Offset(eye.x + dx - w / 2f, eye.y + dy - h / 2f)
    if (eye.whole) {
        drawOval(
            color = color,
            topLeft = topLeft,
            size = Size(w, h),
            alpha = alpha.coerceIn(0f, 1f),
            style = Stroke(width),
            blendMode = blend
        )
    } else {
        // Part of the ring (happy arch), with rounded ends
        drawArc(
            color = color,
            startAngle = eye.startAngle,
            sweepAngle = eye.sweep,
            useCenter = false,
            topLeft = topLeft,
            size = Size(w, h),
            alpha = alpha.coerceIn(0f, 1f),
            style = Stroke(width, cap = StrokeCap.Round),
            blendMode = blend
        )
    }
}

// Soft pastel rainbow for the iridescent sheen; position 0..1 goes around the colors once
private val SHEEN = listOf(
    Color(0xFFFFD1F4), Color(0xFFD1E8FF), Color(0xFFD6FFF0), Color(0xFFFFF4CF), Color(0xFFE4D4FF)
)

private fun sheenAt(position: Float): Color {
    val p = ((position % 1f) + 1f) % 1f * SHEEN.size
    val i = p.toInt() % SHEEN.size
    return lerp(SHEEN[i], SHEEN[(i + 1) % SHEEN.size], p - p.toInt())
}

// Draws one eye in the style chosen in settings
fun DrawScope.drawEye(
    eye: EyeShape,
    trail: List<EyeShape>,
    ringWidth: Float,
    brightness: Float,
    time: Float,
    side: Int,
    settings: Settings
) {
    if (settings.holographic) {
        drawHoloEye(eye, trail, ringWidth, brightness, time, side, settings)
    } else {
        // Classic: bright, nearly white cyan; dims when asleep
        ring(eye, Color(0xFFF2FFFF), ringWidth, brightness, blend = BlendMode.SrcOver)
    }
}

// Holographic eye: white ring with drifting cyan/magenta color fringes, a soft glow,
// a slowly turning rainbow sheen, bright edges, a gliding glint, and a short trail.
// Each effect can be switched off or adjusted on the Eyes tab in settings.
fun DrawScope.drawHoloEye(
    eye: EyeShape,
    trail: List<EyeShape>,
    ringWidth: Float,
    brightness: Float,
    time: Float,
    side: Int,
    look: Settings
) {
    val cyan = Color(0xFF00F0FF)
    val magenta = Color(0xFFFF2BD6)

    // 1. Trail: faint colored ghosts where the eye just was (only when it's moving)
    if (look.trail) {
        trail.forEachIndexed { i, old ->
            if (hypot(old.x - eye.x, old.y - eye.y) > ringWidth * 0.1f) {
                val fade = (i + 1f) / (trail.size + 1f)  // oldest is faintest
                val color = if (i % 2 == 0 || !look.fringes) cyan else magenta
                ring(old, color, ringWidth * 0.7f, 0.25f * fade * brightness)
            }
        }
    }

    // 2. Soft glow around the ring
    if (look.glow > 0f) {
        ring(eye, Color.White, ringWidth * 2.6f, 0.05f * look.glow * brightness)
        ring(eye, Color(0xFFCFFBFF), ringWidth * 1.7f, 0.09f * look.glow * brightness)
    }

    // 3. Chromatic aberration: cyan and magenta copies drift around the ring in opposite
    //    directions, and lag behind when the eye moves
    if (look.fringes) {
        val previous = trail.lastOrNull() ?: eye
        val maxLag = ringWidth * 0.5f
        val lagX = ((previous.x - eye.x) * 0.5f).coerceIn(-maxLag, maxLag)
        val lagY = ((previous.y - eye.y) * 0.5f).coerceIn(-maxLag, maxLag)
        val t = time * look.fringeSpeed
        val drift = ringWidth * look.fringeSize * (0.12f + 0.05f * sin(t * 2.3f + side))
        val angle = t * 1.6f + side * 1.1f
        val dx = cos(angle) * drift
        val dy = sin(angle * 0.7f) * drift
        ring(eye, cyan, ringWidth * 0.9f, 0.95f * brightness, dx + lagX, dy + lagY)
        ring(eye, magenta, ringWidth * 0.9f, 0.95f * brightness, -dx + lagX * 0.5f, -dy + lagY * 0.5f)
    }

    // 4. White core (full width when there are no color fringes around it)
    val core = if (look.fringes) ringWidth * 0.72f else ringWidth
    ring(eye, Color.White, core, brightness)

    // 5. Iridescent sheen: a pastel rainbow that slowly turns, tinting the white
    if (look.sheen > 0f) {
        val phase = time * 0.08f * side
        val stops = Array(13) { k -> k / 12f to sheenAt(k / 12f + phase) }
        drawArc(
            brush = Brush.sweepGradient(*stops, center = Offset(eye.x, eye.y)),
            startAngle = eye.startAngle,
            sweepAngle = eye.sweep,
            useCenter = false,
            topLeft = Offset(eye.x - eye.width / 2f, eye.y - eye.height / 2f),
            size = Size(eye.width, eye.height),
            alpha = (0.6f * look.sheen * brightness).coerceIn(0f, 1f),
            style = Stroke(core, cap = if (eye.whole) StrokeCap.Butt else StrokeCap.Round),
            blendMode = BlendMode.Multiply
        )
    }

    // 6. Luminous edges: thin bright lines along the outer and inner edge
    if (look.edges) {
        ring(eye, Color.White, ringWidth * 0.08f, 0.85f * brightness, grow = ringWidth * 0.44f)
        ring(eye, Color.White, ringWidth * 0.08f, 0.55f * brightness, grow = -ringWidth * 0.44f)
    }

    // 7. A small glint gliding around the outside of the ring (not on a happy arch)
    if (!look.glint || !eye.whole) return
    val glintW = eye.width + ringWidth
    val glintH = max(eye.height + ringWidth, 1f)
    drawArc(
        color = Color.White,
        startAngle = (time * 50f + side * 120f) % 360f,
        sweepAngle = 30f,
        useCenter = false,
        topLeft = Offset(eye.x - glintW / 2f, eye.y - glintH / 2f),
        size = Size(glintW, glintH),
        alpha = 0.7f * brightness,
        style = Stroke(ringWidth * 0.18f, cap = StrokeCap.Round),
        blendMode = BlendMode.Plus
    )
}

// CRT look: dark lines across the whole picture, `spacing` pixels apart. `thickness` is how
// much of each stripe is dark, with a soft edge either side (like a CRT's glowing beam).
// Each line is drawn as its own pair of rectangles at an exact pixel position. (It used to be one
// repeating gradient, but phone GPUs work that out in low precision: partway down the screen the
// stripes changed pattern, which showed as a faint dark box over the eyes.) The spacing is rounded
// to whole pixels too, so every stripe lands on the pixel grid the same way (no moiré bands).
fun DrawScope.drawScanLines(spacing: Float, thickness: Float) {
    val step = Math.round(spacing).coerceAtLeast(2).toFloat()
    val edge = thickness.coerceIn(0.05f, 0.9f) / 2f   // dark part on each side of a line, as a share of the step
    val fade = minOf(0.12f, (1f - 2f * edge) / 3f)     // the soft edge, as a share of the step
    val dark = edge * step
    val soft = dark + fade * step
    // The soft band underneath, then the dark core on top (together 80% dark in the middle)
    val softColor = Color.Black.copy(alpha = 0.3f)
    val darkColor = Color.Black.copy(alpha = 0.714f)
    val w = size.width
    var y = 0f
    while (y < size.height + step) {
        drawRect(softColor, Offset(0f, y - soft), Size(w, soft * 2f))
        drawRect(darkColor, Offset(0f, y - dark), Size(w, dark * 2f))
        y += step
    }
}

// Countdown ring: a thin ring around the eye that drains as a timer or reminder runs down.
// `left` is how much time is left (1 = just set, 0 = due). The bright end moves back toward
// the top; in the last moments it pulses.
fun DrawScope.drawTimerRing(
    eye: EyeShape, ringWidth: Float, left: Float, time: Float, brightness: Float, color: Color = RING_COLOR
) {
    val space = ringWidth * 1.6f
    val w = eye.width + space * 2f
    val h = max(eye.height, eye.width * 0.85f) + space * 2f
    val topLeft = Offset(eye.x - w / 2f, eye.y - h / 2f)
    val line = ringWidth * 0.16f
    val pulse = if (left < 0.05f) 0.6f + 0.4f * sin(time * 10f) else 1f
    val alpha = brightness.coerceIn(0.4f, 1f) * pulse
    // The faint track of the whole time, then what's left of it, bright, with a soft glow
    drawOval(Color.White, topLeft, Size(w, h), alpha = 0.07f * alpha, style = Stroke(line))
    val sweep = 360f * left
    drawArc(
        color, -90f, sweep, false, topLeft, Size(w, h),
        alpha = 0.22f * alpha, style = Stroke(line * 3f, cap = StrokeCap.Round), blendMode = BlendMode.Plus
    )
    drawArc(
        lerp(color, Color.White, 0.5f), -90f, sweep, false, topLeft, Size(w, h),
        alpha = 0.85f * alpha, style = Stroke(line, cap = StrokeCap.Round), blendMode = BlendMode.Plus
    )
    // A small bright bead at the moving end
    val angle = Math.toRadians((-90f + sweep).toDouble())
    val bead = Offset(eye.x + w / 2f * cos(angle).toFloat(), eye.y + h / 2f * sin(angle).toFloat())
    drawCircle(Color.White, line * 1.3f, bead, alpha = 0.9f * alpha, blendMode = BlendMode.Plus)
}

// Music playing: four little bars dancing in the top corner, like a level meter. Each bar
// moves at its own pace; `beat` (0..1, from the beat it hears) gives them all a kick. The icon
// drifts a few pixels over the minutes so the same pixels aren't lit for hours (burn-in).
fun DrawScope.drawMusicPlaying(c: Offset, r: Float, time: Float, strength: Float, beat: Float, color: Color) {
    val drift = Offset(sin(time * 0.013f) * r * 0.3f, cos(time * 0.017f) * r * 0.3f)
    val bottom = c.y + drift.y + r
    val width = r * 0.32f
    for (k in 0 until 4) {
        val wave = 0.5f + 0.5f * sin(time * (5.1f + k * 1.7f) + k * 2.1f) * sin(time * (2.3f + k * 0.9f) + k)
        val level = (0.25f + 0.55f * wave + 0.35f * beat).coerceIn(0.15f, 1f)
        val x = c.x + drift.x + (k - 1.5f) * r * 0.55f
        val top = bottom - 2f * r * level
        drawLine(color, Offset(x, bottom), Offset(x, top), width * 2.2f, StrokeCap.Round, alpha = 0.18f * strength, blendMode = BlendMode.Plus)
        drawLine(color, Offset(x, bottom), Offset(x, top), width, StrokeCap.Round, alpha = 0.85f * strength, blendMode = BlendMode.Plus)
    }
}

// The colour each kind of weather gives the eyes
fun weatherTint(kind: String, isDay: Boolean): Color? = when (kind) {
    "clear" -> if (isDay) Color(0xFFFFC857) else Color(0xFFBFD4FF)
    "cloudy" -> Color(0xFFB9C3CE)
    "fog" -> Color(0xFFD5DADF)
    "rain" -> Color(0xFF5AA9FF)
    "snow" -> Color(0xFFDDEFFF)
    "storm" -> Color(0xFFA98BFF)
    else -> null
}

// A big animated weather icon (the zoomed-in weather view), drawn in colour as glowing lines
// with faint cyan and magenta fringes, like the eyes. c = centre, r = radius it fits in.
fun DrawScope.drawWeatherIcon(c: Offset, r: Float, kind: String, isDay: Boolean, time: Float, alpha: Float) {
    if (alpha <= 0.01f) return
    val line = r * 0.075f
    val sunColor = Color(0xFFFFC23A)
    val moonColor = Color(0xFFE6EDFF)
    val starColor = Color(0xFFFFF0A8)
    val rainColor = Color(0xFF4FA8FF)
    val snowColor = Color(0xFFC4EAFF)
    val boltColor = Color(0xFFFFE34A)
    val cloudColor = when (kind) {
        "storm" -> Color(0xFFB3A6E0)
        "rain" -> Color(0xFFC6D6EA)
        "fog" -> Color(0xFFC9CFD8)
        else -> Color(0xFFEDF3FA)
    }
    // Draws a shape four times: a faint cyan and magenta copy just off it, a wide soft glow, then
    // the coloured line itself
    fun holo(core: Color, draw: DrawScope.(dx: Float, dy: Float, color: Color, a: Float, width: Float) -> Unit) {
        val drift = line * 0.45f
        draw(-drift, -drift * 0.5f, Color(0xFF00F0FF), 0.22f * alpha, line)
        draw(drift, drift * 0.5f, Color(0xFFFF2BD6), 0.18f * alpha, line)
        draw(0f, 0f, core, 0.25f * alpha, line * 2.6f)
        draw(0f, 0f, core, alpha, line * 0.85f)
    }
    fun strokePath(path: Path, core: Color) = holo(core) { dx, dy, color, a, w ->
        translate(dx, dy) {
            drawPath(path, color, alpha = a, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round), blendMode = BlendMode.Plus)
        }
    }
    // A cloud: three bumps on a flat base, drifting gently
    fun cloud(cx: Float, cy: Float, scale: Float): Path {
        val k = r * scale
        val bumps = Path().apply {
            addOval(Rect(Offset(cx - k * 0.3f, cy + k * 0.02f), k * 0.24f))
            addOval(Rect(Offset(cx + k * 0.02f, cy - k * 0.12f), k * 0.32f))
            addOval(Rect(Offset(cx + k * 0.34f, cy + k * 0.06f), k * 0.2f))
            addRoundRect(RoundRect(Rect(cx - k * 0.5f, cy + k * 0.02f, cx + k * 0.52f, cy + k * 0.26f), CornerRadius(k * 0.12f)))
        }
        return Path().apply { op(bumps, Path(), PathOperation.Union) }
    }
    val sway = sin(time * 0.7f) * r * 0.04f
    when (kind) {
        "clear" -> if (isDay) {
            // The sun: a warm glowing disc with rays slowly turning and breathing
            drawCircle(
                Brush.radialGradient(listOf(sunColor.copy(alpha = 0.45f * alpha), Color.Transparent), c, r * 0.42f),
                r * 0.42f, c, blendMode = BlendMode.Plus
            )
            holo(sunColor) { dx, dy, color, a, w ->
                drawCircle(color, r * 0.3f, Offset(c.x + dx, c.y + dy), alpha = a, style = Stroke(w), blendMode = BlendMode.Plus)
                for (k in 0 until 8) {
                    val angle = k * PI.toFloat() / 4f + time * 0.35f
                    val pulse = 0.5f + 0.5f * sin(time * 2.2f + k)
                    val from = r * 0.45f
                    val to = r * (0.62f + 0.08f * pulse)
                    drawLine(
                        color, Offset(c.x + dx + cos(angle) * from, c.y + dy + sin(angle) * from),
                        Offset(c.x + dx + cos(angle) * to, c.y + dy + sin(angle) * to),
                        w, StrokeCap.Round, alpha = a, blendMode = BlendMode.Plus
                    )
                }
            }
        } else {
            // A crescent moon and two twinkling stars
            val moon = Path().apply {
                op(
                    Path().apply { addOval(Rect(c, r * 0.38f)) },
                    Path().apply { addOval(Rect(Offset(c.x + r * 0.2f, c.y - r * 0.12f), r * 0.33f)) },
                    PathOperation.Difference
                )
            }
            strokePath(moon, moonColor)
            for (k in 0..1) {
                val p = Offset(c.x + r * (0.3f + 0.15f * k), c.y - r * (0.4f - 0.5f * k))
