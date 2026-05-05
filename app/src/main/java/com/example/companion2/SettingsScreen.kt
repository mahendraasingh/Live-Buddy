@file:OptIn(ExperimentalLayoutApi::class)

package com.example.companion2

import androidx.compose.runtime.mutableIntStateOf
import androidx.core.net.toUri
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.random.Random
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.delay

// ---------------- Settings screen (long-press the eyes to open) ----------------
//
// Layout: a side list of every section on the left (all visible at once, no hunting), and the
// chosen section on the right, under its title and a big Back button.

// Settings colors: deep near-black, soft holographic cyan, quiet gray text
val Accent = Color(0xFF5CE1FF)
val AccentSoft = Color(0xFFB794FF)  // the violet half of the holographic sheen
val Muted = Color(0xFF8A93A3)
val Ink = Color(0xFFF2F4F7)
val Backdrop = Color(0xFF08090C)
val Panel = Color(0xFF111319)
val Hairline = Color(0xFF232731)

val SettingsColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF00141B),
    primaryContainer = Color(0xFF0E3A47),
    onPrimaryContainer = Ink,
    secondary = Accent,
    onSecondary = Color(0xFF00141B),
    secondaryContainer = Color(0xFF16323B),
    onSecondaryContainer = Ink,
    background = Backdrop,
    onBackground = Ink,
    surface = Panel,
    onSurface = Ink,
    surfaceVariant = Color(0xFF1A1D25),
    onSurfaceVariant = Muted,
    outline = Color(0xFF39404D),
    outlineVariant = Hairline
)

// The sections, with a line under each title saying what's in it
private class Section(val name: String, val about: String)

private val SECTIONS = listOf(
    Section("Orbit", "Its name, voice and personality, and how lively it is."),
    Section("Eyes", "How Orbit looks. Your changes show live."),
    Section("Music", "Just ask. Tap Orbit, hold up a hand or cover its eyes to stop."),
    Section("Privacy", "What it sees and what it remembers."),
    Section("Device", "Your key, starting by itself, the neck, and phone care.")
)

@Composable
fun SettingsScreen(
    settings: Settings,
    mic: Microphone,
    gemini: GeminiLive,
    wake: WakeWord,
    life: InnerLife,
    neck: Neck,
    heat: HeatWatch,
    sounds: Sounds,
    weather: Weather,
    desk: DeskLink,
    gestures: Gestures,
    people: People,
    calendar: DayCalendar,
    player: MusicControl,
    onHatch: () -> Unit,
    onTryMove: (IdleMove) -> Unit,
    onFindScreen: () -> Unit,
    onClose: () -> Unit
) {
    // Opens on Orbit, or on Device if there's no key yet (that's where it goes)
    var tab by remember { mutableIntStateOf(if (gemini.hasKey()) 0 else SECTIONS.lastIndex) }

    MaterialTheme(colorScheme = SettingsColors) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(Color(0xFF0D0F14), Backdrop)))
        ) {
            Row(Modifier.fillMaxSize().padding(16.dp)) {
                SectionList(tab) { tab = it }
                Spacer(Modifier.width(24.dp))
                Column(Modifier.weight(1f).fillMaxSize()) {
                    // Title of the section, and the way back to the eyes
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 16.dp)) {
                            Text(
                                SECTIONS[tab].name, fontSize = 28.sp, fontWeight = FontWeight.SemiBold,
                                color = Ink, letterSpacing = (-0.3).sp
                            )
                            Text(SECTIONS[tab].about, fontSize = 14.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        BackButton(onClose)
                    }
                    Crossfade(targetState = tab, animationSpec = tween(180), label = "section") { shown ->
                        val name = SECTIONS[shown].name
                        if (name == "Eyes") {
                            // Eyes: live preview on the left, options scrolling on the right
                            Row(Modifier.fillMaxSize().padding(top = 12.dp)) {
                                EyePreview(
                                    settings,
                                    Modifier.weight(0.42f).fillMaxSize().padding(bottom = 8.dp)
                                        .clip(RoundedCornerShape(24.dp)).background(Color.Black)
                                )
                                Spacer(Modifier.width(20.dp))
                                SettingsPage(Modifier.weight(0.58f)) { EyesPage(settings) }
                            }
                        } else {
                            SettingsPage(Modifier.fillMaxSize()) {
                                when (name) {
                                    "Orbit" -> OrbitPage(settings, mic, gemini, wake, life, sounds, weather, gestures, onHatch, onTryMove)
                                    "Music" -> MusicPage(settings, player)
                                    "Privacy" -> PrivacyPage(settings, people, calendar)
                                    else -> DevicePage(settings, gemini, heat, neck, desk, player, onFindScreen)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// The list of sections down the left side. Every section fits without scrolling on a phone
// held sideways; on a very short screen the list scrolls rather than hiding anything.
@Composable
private fun SectionList(selected: Int, onSelect: (Int) -> Unit) {
    Column(
        Modifier
            .width(212.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(24.dp))
            .background(Panel)
            .border(1.dp, Hairline, RoundedCornerShape(24.dp))
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        SECTIONS.forEachIndexed { i, section ->
            val on = i == selected
            val tint = if (on) Accent else Muted
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (on) Accent.copy(alpha = 0.12f) else Color.Transparent)
                    .clickable { onSelect(i) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SectionIcon(section.name, tint)
                Spacer(Modifier.width(12.dp))
                Text(
                    section.name, fontSize = 15.sp, maxLines = 1,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) Ink else Muted
                )
            }
        }
    }
}

// Back to the eyes: big and easy to hit, with a soft holographic edge
@Composable
private fun BackButton(onClick: () -> Unit) {
    Box(
        Modifier
            .height(56.dp)
            .width(176.dp)
            .clip(CircleShape)
            .background(Brush.horizontalGradient(listOf(Accent.copy(alpha = 0.22f), AccentSoft.copy(alpha = 0.22f))))
            .border(1.dp, Brush.horizontalGradient(listOf(Accent, AccentSoft)), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text("Back", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Ink)
    }
}

// Small line icons for the sections, drawn in code (no icon library needed)
@Composable
private fun SectionIcon(name: String, color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val line = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (name) {
            "Orbit" -> {  // a speech bubble
                drawRoundRect(color, Offset(w * 0.08f, h * 0.14f), Size(w * 0.84f, h * 0.58f), CornerRadius(w * 0.2f), style = line)
                drawPath(Path().apply {
                    moveTo(w * 0.3f, h * 0.72f); lineTo(w * 0.24f, h * 0.92f); lineTo(w * 0.5f, h * 0.72f)
                }, color, style = line)
            }
            "Eyes" -> {  // Orbit's two eyes
                drawCircle(color, w * 0.19f, Offset(w * 0.28f, h * 0.5f), style = line)
                drawCircle(color, w * 0.19f, Offset(w * 0.72f, h * 0.5f), style = line)
            }
            "Sound & life" -> {  // a little sound wave
                listOf(0.35f, 0.7f, 1f, 0.55f).forEachIndexed { i, tall ->
                    val x = w * (0.2f + 0.2f * i)
                    drawLine(color, Offset(x, h * (0.5f - 0.38f * tall)), Offset(x, h * (0.5f + 0.38f * tall)), line.width, StrokeCap.Round)
                }
            }
            "Music" -> {  // a music note
                drawCircle(color, w * 0.15f, Offset(w * 0.32f, h * 0.74f), style = line)
                drawLine(color, Offset(w * 0.47f, h * 0.74f), Offset(w * 0.47f, h * 0.14f), line.width, StrokeCap.Round)
                drawPath(Path().apply {
                    moveTo(w * 0.47f, h * 0.14f)
                    cubicTo(w * 0.55f, h * 0.22f, w * 0.7f, h * 0.3f, w * 0.8f, h * 0.32f)
                }, color, style = line)
            }
            "Privacy" -> {  // a padlock
                drawRoundRect(color, Offset(w * 0.2f, h * 0.44f), Size(w * 0.6f, h * 0.44f), CornerRadius(w * 0.08f), style = line)
                drawArc(color, 180f, 180f, false, Offset(w * 0.32f, h * 0.12f), Size(w * 0.36f, h * 0.5f), style = line)
            }
            "Memory" -> {  // a heart
                drawPath(Path().apply {
                    moveTo(w * 0.5f, h * 0.86f)
                    cubicTo(w * 0.02f, h * 0.55f, w * 0.12f, h * 0.06f, w * 0.5f, h * 0.3f)
                    cubicTo(w * 0.88f, h * 0.06f, w * 0.98f, h * 0.55f, w * 0.5f, h * 0.86f)
                    close()
                }, color, style = line)
            }
            "Device" -> {  // a phone on its side, like Orbit's
                drawRoundRect(color, Offset(w * 0.06f, h * 0.24f), Size(w * 0.88f, h * 0.52f), CornerRadius(w * 0.1f), style = line)
                drawCircle(color, w * 0.08f, Offset(w * 0.38f, h * 0.5f), style = line)
                drawCircle(color, w * 0.08f, Offset(w * 0.62f, h * 0.5f), style = line)
            }
            "Moon" -> {  // a crescent moon (spare)
                val moon = Path().apply {
                    op(
                        Path().apply { addOval(Rect(w * 0.12f, h * 0.12f, w * 0.88f, h * 0.88f)) },
                        Path().apply { addOval(Rect(w * 0.36f, h * 0.02f, w * 1.06f, h * 0.72f)) },
                        PathOperation.Difference
                    )
                }
                drawPath(moon, color, style = line)
            }
            "Neck" -> {  // a head on a neck
                drawCircle(color, w * 0.2f, Offset(w * 0.5f, h * 0.3f), style = line)
                drawLine(color, Offset(w * 0.5f, h * 0.5f), Offset(w * 0.5f, h * 0.82f), line.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.24f, h * 0.86f), Offset(w * 0.76f, h * 0.86f), line.width, StrokeCap.Round)
            }
            "Computer" -> {  // a monitor
                drawRoundRect(color, Offset(w * 0.08f, h * 0.16f), Size(w * 0.84f, h * 0.52f), CornerRadius(w * 0.08f), style = line)
                drawLine(color, Offset(w * 0.5f, h * 0.68f), Offset(w * 0.5f, h * 0.84f), line.width, StrokeCap.Round)
                drawLine(color, Offset(w * 0.32f, h * 0.86f), Offset(w * 0.68f, h * 0.86f), line.width, StrokeCap.Round)
            }
            else -> {  // "i" in a circle
                drawCircle(color, w * 0.42f, Offset(w * 0.5f, h * 0.5f), style = line)
                drawCircle(color, line.width * 0.7f, Offset(w * 0.5f, h * 0.31f))
                drawLine(color, Offset(w * 0.5f, h * 0.46f), Offset(w * 0.5f, h * 0.7f), line.width, StrokeCap.Round)
            }
        }
    }
}

// A scrolling column of settings, kept to a comfortable reading width
@Composable
fun SettingsPage(modifier: Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(top = 8.dp, bottom = 40.dp, end = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            content()
        }
    }
}

// The start of a setting: its name, and a short explanation in plain words
@Composable
fun SettingTitle(title: String, help: String) {
    Column(Modifier.padding(top = 18.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Spacer(Modifier.height(2.dp))
        Text(help, fontSize = 14.sp, color = Muted, lineHeight = 20.sp)
    }
}

// A row of choices that wraps onto the next line instead of running off the screen
@Composable
fun ChoiceRow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

// A pill you pick: glowing outline and tint when chosen, a quiet outline when not
@Composable
fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .height(40.dp)
            .clip(CircleShape)
            .background(if (selected) Accent.copy(alpha = 0.16f) else Color.Transparent)
            .border(1.dp, if (selected) Accent else Color(0xFF39404D), CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, fontSize = 15.sp, color = if (selected) Accent else Ink,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}

// The voices as a grid of cards: tap one to choose it and hear it say hello
@Composable
fun VoicePicker(settings: Settings, gemini: GeminiLive) {
    val context = LocalContext.current
    val samples = remember { VoiceSamples(context.applicationContext) }
    DisposableEffect(Unit) { onDispose { samples.stop() } }
    // The sample player works in the background; check on it a few times a second
    var loading by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf("") }
    var tick by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            loading = samples.loading
            playing = samples.playing
            problem = samples.problem
            tick = (System.currentTimeMillis() % 100_000L) / 1000f
            delay(60)
        }
    }
    VOICE_KINDS.forEach { kind ->
        // Grouped: female, male, in between
        Text(kind.uppercase(), fontSize = 12.sp, color = Muted, letterSpacing = 1.2.sp, modifier = Modifier.padding(top = 4.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            VOICES.filter { it.kind == kind }.forEach { voice ->
                val name = voice.name
                val sound = voice.sound
                val chosen = settings.voice == name
                Row(
                    Modifier
                        .width(164.dp)
                        .height(58.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (chosen) Accent.copy(alpha = 0.14f) else Color(0xFF15181F))
                        .border(1.dp, if (chosen) Accent else Hairline, RoundedCornerShape(16.dp))
                        .clickable {
                            settings.voice = name
                            samples.play(gemini.key(), name, settings.companionName)
                        }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold, color = if (chosen) Accent else Ink
                        )
                        Text(sound, fontSize = 12.sp, color = Muted, maxLines = 1)
                    }
                    // Little bars dance while it plays; a pulsing dot while the sample is fetched
                    when (name) {
                        playing -> Canvas(Modifier.size(18.dp)) {
                            for (i in 0..2) {
                                val tall = 0.35f + 0.65f * abs(sin(tick * 9f + i * 1.3f))
                                val x = size.width * (0.2f + 0.3f * i)
                                drawLine(
                                    Accent, Offset(x, size.height * (1f - tall)), Offset(x, size.height),
                                    2.5.dp.toPx(), StrokeCap.Round
                                )
                            }
                        }
                        loading -> Canvas(Modifier.size(18.dp)) {
                            drawCircle(Accent, size.width * 0.18f, alpha = 0.4f + 0.6f * abs(sin(tick * 5f)))
                        }
                        else -> Canvas(Modifier.size(18.dp)) {  // a small "play" triangle
                            drawPath(Path().apply {
                                moveTo(size.width * 0.3f, size.height * 0.2f)
                                lineTo(size.width * 0.82f, size.height * 0.5f)
                                lineTo(size.width * 0.3f, size.height * 0.8f)
                                close()
                            }, Muted)
                        }
                    }
                }
            }
        }
    }
    when {
        problem.isNotEmpty() -> Text(problem, color = Accent, fontSize = 14.sp)
        loading != null -> Text("Getting $loading's voice (the first time takes a few seconds)…", color = Muted, fontSize = 14.sp)
    }
}

// Entering and testing the Gemini key (settings, and the welcome setup)
@Composable
fun KeySetup(settings: Settings, gemini: GeminiLive) {
    val links = LocalUriHandler.current
    val context = LocalContext.current
    var showKey by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf("") }
    if (!gemini.hasKey()) {
        Text("Add a key to start talking.", color = Accent, fontSize = 16.sp)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = settings.apiKey,
            onValueChange = { settings.apiKey = it.trim() },
            singleLine = true,
            placeholder = { Text("Paste your key here (it starts with AIza)") },
            visualTransformation =
                if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { links.openUri("https://aistudio.google.com/apikey") }) {
            Text("Get a free key")
        }
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val pasted = clipboard.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
            if (!pasted.isNullOrBlank()) {
                settings.apiKey = pasted
                testResult = ""
            }
        }) { Text("Paste") }
        Button(
            onClick = {
                testResult = "Testing…"
                testKey(settings.apiKey.ifBlank { BuildConfig.GEMINI_API_KEY }) { testResult = it }
            },
            enabled = gemini.hasKey()
        ) { Text("Test") }
        Text(testResult, color = if (testResult.startsWith("✓")) Accent else Color.Gray)
    }
    if (settings.apiKey.isBlank() && gemini.hasKey()) {
        Text(
            "No key entered, so this test build is using your key from local.properties. " +
                "Published versions won't have it.",
            color = Muted
        )
    }
}

// Live microphone loudness bar, with a white line at the "counts as talking" level
@Composable
fun LevelMeter(mic: Microphone, threshold: Float) {
    var level by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        while (true) {
            level = mic.level
            delay(50)
        }
    }
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        val scale = 0.5f  // the bar's full width = loudness 0.5
        drawRect(Color(0xFF2A2A33))
        drawRect(
            if (level > threshold) Accent else Color.Gray,
            size = Size(size.width * (level / scale).coerceIn(0f, 1f), size.height)
        )
        drawRect(
            Color.White,
            topLeft = Offset(size.width * (threshold / scale) - 2f, 0f),
            size = Size(4f, size.height)
        )
    }
}

// A setting with a title, a short explanation, and an on/off switch on the right
@Composable
fun SwitchSetting(title: String, help: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).padding(end = 16.dp)) { SettingTitle(title, help) }
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.padding(top = 18.dp))
    }
}

@Composable
fun EyeSettings(settings: Settings) {
    val context = LocalContext.current
    var shareResult by remember { mutableStateOf("") }
    SettingTitle("Style", "How the eyes look. The preview shows your changes live.")
    ChoiceRow {
        Choice("Holographic", settings.holographic) { settings.holographic = true }
        Choice("Classic", !settings.holographic) { settings.holographic = false }
        TextButton(onClick = { settings.resetEyeLook() }) { Text("Reset all") }
    }
    // Share a look with other Orbit owners (or try theirs): it's just a line of text
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Orbit eyes", settings.eyeLookCode()))
            shareResult = "Copied! Paste it anywhere to share your look."
        }) { Text("Copy my look") }
        OutlinedButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val pasted = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
            shareResult = if (settings.applyEyeLookCode(pasted)) "✓ New look applied" else
                "That isn't an Orbit look (it starts with ORBIT-EYES:)"
        }) { Text("Paste a look") }
    }
    if (shareResult.isNotEmpty()) Text(shareResult, color = Accent, fontSize = 14.sp)

    SettingTitle("Eye size", "")
    Slider(value = settings.eyeSize, onValueChange = { settings.eyeSize = it }, valueRange = 0.6f..1.3f)
    SettingTitle("Ring thickness", "")
    Slider(
        value = settings.ringThickness,
        onValueChange = { settings.ringThickness = it },
        valueRange = 0.4f..2f
    )

    SwitchSetting(
        "Scan lines", "Very fine lines like an old CRT screen. You'll mostly notice them up close.",
        settings.scanLines
    ) { settings.scanLines = it }
    if (settings.scanLines) {
        SettingTitle(
            "Number of lines: ${settings.scanCount.toInt()}",
            "How many lines from the top of the screen to the bottom. Fewer lines are bigger."
        )
        Slider(
            value = settings.scanCount,
            onValueChange = { settings.scanCount = it },
            valueRange = 30f..400f
        )
        SettingTitle(
            "Line thickness",
            "How fat the dark lines are compared to the glow between them. " +
                "On big lines, the glow gets rounded edges."
        )
        Slider(
            value = settings.scanThickness,
            onValueChange = { settings.scanThickness = it },
            valueRange = 0.1f..0.8f
        )
    }

    if (!settings.holographic) return

    SwitchSetting(
        "Color fringes", "Cyan and magenta edges that drift around the ring.",
        settings.fringes
    ) { settings.fringes = it }
    if (settings.fringes) {
        SettingTitle("Fringe spread", "How far the colors sit from the white ring.")
        Slider(value = settings.fringeSize, onValueChange = { settings.fringeSize = it }, valueRange = 0.2f..3f)
        SettingTitle("Fringe movement", "How fast the colors drift. All the way left stops them.")
        Slider(value = settings.fringeSpeed, onValueChange = { settings.fringeSpeed = it }, valueRange = 0f..3f)
    }

    SwitchSetting("Trail", "Faint colored ghosts left behind when the eyes move.", settings.trail) {
        settings.trail = it
    }
    if (settings.trail) {
        SettingTitle("Trail length", "")
        Slider(
            value = settings.trailLength,
            onValueChange = { settings.trailLength = it },
            valueRange = 2f..15f
        )
    }

    SettingTitle("Glow", "Soft halo around the ring. All the way left turns it off.")
    Slider(value = settings.glow, onValueChange = { settings.glow = it }, valueRange = 0f..3f)

    SettingTitle("Rainbow sheen", "Pastel shimmer over the white. All the way left turns it off.")
    Slider(value = settings.sheen, onValueChange = { settings.sheen = it }, valueRange = 0f..1.6f)

    SwitchSetting("Bright edges", "Thin bright lines along the ring's edges.", settings.edges) {
        settings.edges = it
    }
    SwitchSetting("Glint", "A small light gliding around the rim.", settings.glint) {
        settings.glint = it
    }
}

// The eyes on their own (settings preview, welcome setup): they look about like real eyes:
// short glances, now and then a bigger look around or straight at you, landing with a tiny
// overshoot, and blinking every few seconds
@Composable
fun EyePreview(settings: Settings, modifier: Modifier) {
    val screenHeight = with(LocalDensity.current) {
        LocalConfiguration.current.screenHeightDp.dp.toPx()
    }
    var time by remember { mutableFloatStateOf(0f) }
    var lookX by remember { mutableFloatStateOf(0f) }
    var lookY by remember { mutableFloatStateOf(0f) }
    var open by remember { mutableFloatStateOf(1f) }
    val trails = remember { mapOf(-1 to ArrayDeque<EyeShape>(), 1 to ArrayDeque<EyeShape>()) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        var last = start
        var targetX = 0f
        var targetY = 0f
        var speedX = 0f
        var speedY = 0f
        var nextLook = 600L
        var nextBlink = 1500L
        var blinkAt = -1000L
        while (true) {
            val now = withFrameNanos { it }
            val ms = (now - start) / 1_000_000L
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
            last = now
            time = ms / 1000f
            if (ms >= nextLook) {
                val pick = Random.nextFloat()
                when {
                    pick < 0.3f -> { targetX = 0f; targetY = 0f }  // back to you
                    pick < 0.8f -> {  // a small glance nearby
                        targetX = (targetX + (Random.nextFloat() - 0.5f) * 0.6f).coerceIn(-0.8f, 0.8f)
                        targetY = (targetY + (Random.nextFloat() - 0.5f) * 0.4f).coerceIn(-0.5f, 0.5f)
