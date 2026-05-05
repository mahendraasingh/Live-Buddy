package com.example.companion2

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// ---------------- The five settings pages ----------------
//
// Each page starts with the few things most people change, then "More…" groups that open for
// everything else. Talking to Orbit changes many of these too ("don't greet me", "louder").

// A group of finer settings that starts closed, so each page stays simple
@Composable
fun MoreOptions(label: String, startOpen: Boolean = false, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(startOpen) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 14.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF15181F))
            .clickable { open = !open }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Ink, modifier = Modifier.weight(1f))
        Text(if (open) "Hide ▴" else "Show ▾", color = Muted, fontSize = 14.sp)
    }
    if (open) {
        Column(Modifier.padding(start = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
    }
}

// A highlighted card with a title and a few lines
@Composable
fun InfoCard(title: String, text: String, content: @Composable () -> Unit = {}) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Accent.copy(alpha = 0.08f))
            .border(1.dp, Accent.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        Text(text, fontSize = 14.sp, color = Muted, lineHeight = 20.sp)
        content()
    }
}

// ---- Orbit: who it is ----

@Composable
fun OrbitPage(
    settings: Settings,
    mic: Microphone,
    gemini: GeminiLive,
    wake: WakeWord,
    life: InnerLife,
    sounds: Sounds,
    weather: Weather,
    gestures: Gestures,
    onHatch: () -> Unit,
    onTryMove: (IdleMove) -> Unit
) {
    val name = settings.companionName.ifBlank { "Orbit" }
    if (!gemini.hasKey()) {
        InfoCard("No Gemini key yet", "$name needs a free key to talk. Add it on the Device page.")
    }

    SettingTitle("Name", "What it calls itself.")
    OutlinedTextField(
        value = settings.companionName,
        onValueChange = { settings.companionName = it },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )

    SettingTitle("Voice", "Tap a voice to hear it.")
    VoicePicker(settings, gemini)

    SettingTitle("Personality", "How it behaves and talks.")
    ChoiceRow {
        PERSONALITIES.forEach { (label, text) ->
            Choice(label, settings.personality == text) { settings.personality = text }
        }
    }

    val lively = settings.liveliness
    SettingTitle(
        "Liveliness: " + when {
            lively < 0.08f -> "Still"
            lively < 0.4f -> "Calm"
            lively < 0.75f -> "Balanced"
            else -> "Lively"
        },
        "How much $name does by itself: glances, little habits, yawns, fireflies. All the way left, it just watches."
    )
    Slider(
        value = lively,
        onValueChange = {
            settings.liveliness = it
            settings.habits = it >= 0.08f
        },
        valueRange = 0f..1f
    )

    SwitchSetting(
        "Talk by saying \"Orby\"",
        "Listens for its name, on the phone only, with a small model trained just for its name " +
            "(other wake words download a free 40 MB speech model the first time). Or just tap the eyes.",
        settings.wakeWordOn
    ) {
        settings.wakeWordOn = it
        if (it) wake.prepare()
    }
    if (settings.wakeWordOn) {
        SwitchSetting(
            "Fast ear for its name",
            "A small model trained just for \"Orbit\", \"Orby\" and \"Or-bee\": it reacts the moment " +
                "you finish saying the name. Turn off to use the slower speech recognizer instead " +
                "(needed for other wake words).",
            settings.fastWake
        ) {
            settings.fastWake = it
            wake.prepare()
        }
        if (settings.fastWake) LearnMyVoice(settings, wake, name)
        SwitchSetting(
            "Connect early",
            "When you start talking to $name while facing it, it connects to Google straight away, so " +
                "if you're saying its name, it's ready sooner. Nothing you say is sent unless you say its name.",
            settings.connectEarly
        ) { settings.connectEarly = it }
        SwitchSetting(
            "Answer \"Yes?\" when called",
            "Says a quick \"Yes?\" or \"Mm-hm?\" in its own voice the moment it hears its name. Recorded " +
                "once in your chosen voice and kept on the phone.",
            settings.wakeReply
        ) { settings.wakeReply = it }
        WakeWordCheck(wake)
    }

    SwitchSetting(
        "Say hello when I arrive",
        "When it sees you after you've been away. This opens a short conversation.",
        settings.greet
    ) { settings.greet = it }

    // Reminders and timers set by voice, with a way to cancel each
    val pending = settings.reminderList()
    if (pending.isNotEmpty()) {
        SettingTitle("Reminders and timers", "Set by voice. When one is due, $name chimes and tells you.")
        val clock = java.time.format.DateTimeFormatter.ofPattern("EEE h:mm a")
        pending.forEach { reminder ->
            val time = java.time.Instant.ofEpochMilli(reminder.first).atZone(java.time.ZoneId.systemDefault())
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${clock.format(time)}   ${reminder.second}", color = Ink, modifier = Modifier.weight(1f))
                TextButton(onClick = { settings.removeReminder(reminder) }) { Text("Cancel") }
            }
        }
    }

    MoreOptions("Talking") {
        SettingTitle("Personality, in words", "Change the words if you like. Takes effect from the next conversation.")
        OutlinedTextField(
            value = settings.personality,
            onValueChange = { settings.personality = it },
            minLines = 3,
            modifier = Modifier.fillMaxWidth()
        )
        SwitchSetting(
            "Let me interrupt",
            "Talk over $name mid-sentence. Conversations play like a speakerphone call so it can " +
                "cancel its own echo. Turn off if it keeps interrupting itself.",
            settings.allowInterrupt
        ) { settings.allowInterrupt = it }
        SwitchSetting(
            "Natural conversation",
            "Replies that suit how you sound, and staying quiet when you're talking to someone else. " +
                "Switches itself off if your key doesn't support it.",
            settings.naturalTalk
        ) { settings.naturalTalk = it }
        SwitchSetting("Web search", "Lets it look up current things like news and scores.", settings.webSearch) {
            settings.webSearch = it
        }
        SwitchSetting("Expressions", "Shows feelings with its eyes while it talks.", settings.expressions) {
            settings.expressions = it
        }
        SwitchSetting("Captions", "Shows what it says as text while it talks.", settings.captions) {
            settings.captions = it
        }
        SwitchSetting(
            "Hints at the bottom",
            "The small fading text like •  talk   ••  sleep   —  settings.",
            settings.showHints
        ) { settings.showHints = it }
        if (settings.greet) {
            SettingTitle("Say hello after I've been away: ${settings.greetAfter.toInt()} minutes", "")
            Slider(value = settings.greetAfter, onValueChange = { settings.greetAfter = it }, valueRange = 2f..60f)
        }
        SettingTitle(
            "End after quiet: ${settings.quietTimeout.toInt()} seconds",
            "A conversation ends by itself after this long with nobody talking, to save your free allowance."
        )
        Slider(value = settings.quietTimeout, onValueChange = { settings.quietTimeout = it }, valueRange = 10f..120f)
        SettingTitle(
            "Voice detection",
            "The bar is the microphone; the white line is how loud counts as talking. Move it up if " +
                "background noise counts, down if it misses your voice."
        )
        LevelMeter(mic, settings.voiceThreshold)
        Slider(value = settings.voiceThreshold, onValueChange = { settings.voiceThreshold = it }, valueRange = 0.02f..0.5f)
        if (settings.wakeWordOn) {
            SettingTitle("Wake words", "Separate them with commas, like \"orbit, orby\".")
            OutlinedTextField(
                value = settings.wakePhrase,
                onValueChange = { settings.wakePhrase = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    MoreOptions("Weather") { WeatherSettings(settings, weather) }

    MoreOptions("Sounds and habits") {
        SoundsAndHabits(settings, sounds, weather, gestures, onTryMove)
    }

    MoreOptions("Its own life") {
        OwnLife(settings, life, onHatch)
    }
}

// The live wake-word check: is sound reaching it, and what does it hear?
@Composable
private fun WakeWordCheck(wake: WakeWord) {
    var wakeStatus by remember { mutableStateOf(wake.status) }
    var wakeCheck by remember { mutableStateOf("") }
    var replyStatus by remember { mutableStateOf(VoiceSamples.replyStatus) }
    LaunchedEffect(Unit) {
        while (true) {
            wakeStatus = wake.status
            replyStatus = VoiceSamples.replyStatus
            val now = System.currentTimeMillis()
            wakeCheck = when {
                now - wake.lastWakeAt < 3000 -> "✓ Heard it!"
                !wakeStatus.startsWith("Ready") -> ""
                now - wake.lastSoundAt > 2000 -> "No sound is reaching it (is the microphone allowed?)"
                wake.lastHeard.isEmpty() -> "Listening… try saying it now"
                else -> "Last heard: \"${wake.lastHeard}\""
            }
            delay(300)
        }
    }
    Text(wakeStatus, color = Accent, fontSize = 14.sp)
    if (wakeCheck.isNotEmpty()) Text(wakeCheck, color = Muted, fontSize = 14.sp)
    if (replyStatus.isNotEmpty()) Text(replyStatus, color = Muted, fontSize = 14.sp)
}

@Composable
private fun SoundsAndHabits(
    settings: Settings,
    sounds: Sounds,
    weather: Weather,
    gestures: Gestures,
    onTryMove: (IdleMove) -> Unit
) {
    val name = settings.companionName.ifBlank { "Orbit" }
    var gestureStatus by remember { mutableStateOf(gestures.status) }
    LaunchedEffect(Unit) {
        while (true) {
            gestureStatus = gestures.status
            delay(300)
        }
    }

    SwitchSetting(
        "Sounds",
        "$name's own soft sounds: start-up, waking, listening, sleeping, reminders.",
        settings.soundsOn
    ) { settings.soundsOn = it }
    if (settings.soundsOn) {
        SettingTitle("Sound volume", "")
        Slider(value = settings.soundVolume, onValueChange = { settings.soundVolume = it }, valueRange = 0.05f..1f)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, sound) in listOf(
                "Start-up" to Sound.WHOOSH, "Wake" to Sound.CHIRP, "Listen" to Sound.LISTEN,
                "Talk ends" to Sound.END, "Reminder" to Sound.CHIME, "Timer" to Sound.TIMER,
                "Sleep" to Sound.SIGH, "Yawn" to Sound.YAWN, "Purr" to Sound.PURR
            )) {
                OutlinedButton(onClick = { sounds.play(sound) }) { Text(label) }
            }
        }
    }
    Text("Try a habit (it plays on the eyes):", color = Muted, fontSize = 14.sp)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (move in IDLE_MOVES) {
            OutlinedButton(onClick = { onTryMove(move) }) { Text(move.name.replace('_', ' ')) }
        }
    }
    SwitchSetting("Smile back", "When you smile at it, it smiles back.", settings.smileBack) { settings.smileBack = it }
    SwitchSetting("Petting", "Stroke across its eyes and it purrs.", settings.petting) { settings.petting = it }
    SwitchSetting(
        "Hand gestures",
        "Wave, 👍, 👎, ✌ and 🤟 get a reaction; a finger to your lips (\"shh\") quiets it. Recognized " +
            "on the phone (an 8 MB model downloads the first time).",
        settings.gesturesOn
    ) { on ->
        settings.gesturesOn = on
        if (on) gestures.prepare()
    }
    if (settings.gesturesOn) Text(gestureStatus, color = Accent, fontSize = 14.sp)
    SwitchSetting(
        "Gentle nudges",
        "A stretch after two hours at the desk, and bed after 11 at night (once).",
        settings.nudges
    ) { settings.nudges = it }
}

@Composable
private fun WeatherSettings(settings: Settings, weather: Weather) {
    val name = settings.companionName.ifBlank { "Orbit" }
    var town by remember { mutableStateOf(settings.weatherTown) }
    var result by remember { mutableStateOf("") }
    var weatherStatus by remember { mutableStateOf(weather.status) }
    LaunchedEffect(Unit) {
        while (true) {
            weatherStatus = weather.status
            delay(300)
        }
    }
    SettingTitle(
        "Your town",
        "Ask $name \"what's the weather?\" and it tells you (and shows it in its eyes). It asks for your " +
            "town the first time, or type it here. Only the town is sent, to Open-Meteo (free, no account)."
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = town,
            onValueChange = { town = it },
            singleLine = true,
            placeholder = { Text("e.g. Portland, Maine") },
            modifier = Modifier.weight(1f)
        )
        Spacer(Modifier.width(8.dp))
        Button(onClick = {
            result = "Looking…"
            kotlin.concurrent.thread { result = weather.setTown(town).substringBefore(". Use") }
        }, enabled = town.isNotBlank()) { Text("Save") }
    }
    if (result.isNotEmpty()) Text(result, color = Accent, fontSize = 14.sp)
    SettingTitle("Units", "")
    ChoiceRow {
        Choice("°C", settings.tempUnit == "C") { settings.tempUnit = "C" }
        Choice("°F", settings.tempUnit == "F") { settings.tempUnit = "F" }
    }
    SwitchSetting(
        "Mention it in the morning",
        "The first hello of the day includes the weather, in one sentence.",
        settings.weatherHello
    ) { settings.weatherHello = it }
    SwitchSetting(
        "Show it in the eyes each morning",
        "The first time it sees you each morning, its eyes show today's weather for a few seconds.",
        settings.weatherOn
    ) { settings.weatherOn = it }
    if (settings.weatherTown.isNotBlank()) {
        OutlinedButton(onClick = { weather.show() }) { Text("Show it now") }
        if (weatherStatus.isNotEmpty()) Text("$weatherStatus  (tap Back to see it)", color = Muted, fontSize = 14.sp)
    }
}

@Composable
private fun OwnLife(settings: Settings, life: InnerLife, onHatch: () -> Unit) {
    val name = settings.companionName.ifBlank { "Orbit" }
    var lifeStatus by remember { mutableStateOf(life.status) }
    LaunchedEffect(Unit) {
        while (true) {
            lifeStatus = life.status
            delay(300)
        }
    }
    SwitchSetting(
        "A hobby of its own",
        "$name studies a hobby a little each day (using Gemini with web search) and keeps a journal. " +
            "It tells you about it when it fits. Suggest a new hobby any time.",
        settings.innerLifeOn
    ) { settings.innerLifeOn = it }
    if (settings.innerLifeOn) {
        SettingTitle("Hobby", "Leave empty and it picks one itself.")
        OutlinedTextField(
            value = settings.hobby,
            onValueChange = { settings.hobby = it },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        SettingTitle("Journal", "What it has learned, newest at the bottom.")
        OutlinedTextField(
            value = settings.journal,
            onValueChange = { settings.journal = it },
            minLines = 4,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { life.doHomework() }) { Text("Do homework now") }
            Text(lifeStatus, color = Muted, fontSize = 14.sp)
        }
    }
    val days = settings.daysKnown()
    SettingTitle(
        "Your friendship",
        if (days == null) "$name hasn't met you properly yet."
        else "You met on ${settings.firstMet} ($days day${if (days == 1L) "" else "s"} ago)."
    )
    OutlinedButton(onClick = onHatch) { Text("Replay its first wake-up") }
}

// ---- Eyes: looks, then fine-tuning ----

val EYE_LOOKS = listOf("Holographic", "Classic", "Neon", "Minimal", "Retro")

@Composable
fun EyesPage(settings: Settings) {
    var look by remember { mutableStateOf("") }
    SettingTitle("Looks", "Pick one; the preview shows it. Fine-tune it below.")
    ChoiceRow {
        EYE_LOOKS.forEach { name ->
            Choice(name, look == name) {
                look = name
                settings.applyEyePreset(name)
            }
        }
    }
    MoreOptions("Customize") { EyeSettings(settings) }
}

// ---- Music ----

@Composable
fun MusicPage(settings: Settings, player: MusicControl) {
    val name = settings.companionName.ifBlank { "Orbit" }
    var access by remember { mutableStateOf(player.hasAccess()) }
    var nowOn by remember { mutableStateOf(player.describe()) }
    var installed by remember { mutableStateOf(player.installedApps()) }
    LaunchedEffect(Unit) {
        while (true) {
            access = player.hasAccess()
            nowOn = player.describe()
            installed = player.installedApps()  // in case one was just installed
            delay(1000)
        }
    }
    val linked = access && installed.isNotEmpty()

    InfoCard(
        "Just ask",
        "\"Play some jazz\", \"something to focus to\", \"play rain\". Radio and $name's own sounds work " +
            "with no account. To stop: tap $name, hold up a hand, or cover its eyes."
    ) {
        Text(nowOn, color = Accent, fontSize = 14.sp)
    }

    // Your own music service, for specific songs and your playlists
    MoreOptions(
        if (linked) "Music accounts  ·  ✓ ${installed.joinToString()}" else "Link music accounts",
        startOpen = !linked
    ) {
        Text(
            "For specific songs and your own playlists, $name uses your music app on this phone, " +
                "signed in to your account. Three steps, once:",
            color = Muted, fontSize = 14.sp, lineHeight = 20.sp
        )
        Text("1.  Tap your music service below. Sign in when it opens (or install it first).", color = Ink, fontSize = 15.sp)
        ChoiceRow {
            MUSIC_APPS.filter { it.third != null }.forEach { (_, label, pkg) ->
                val has = label in installed
                Choice(if (has) "$label ✓" else label, has) { player.openOrGet(pkg!!) }
            }
        }
        Text("2.  Play any song in it for a moment, so $name can find it.", color = Ink, fontSize = 15.sp)
        Text("3.  Tap the button, turn on $name in the list, then come back here.", color = Ink, fontSize = 15.sp)
        if (access) {
            Text("✓ Done. Ask for any song, artist or playlist.", color = Accent, fontSize = 15.sp)
        } else {
            Button(onClick = { player.askAccess() }) { Text("Let $name control music") }
        }
        Text(
            "(Android calls step 3 \"Notification access\". $name only uses it for music; it never " +
                "reads your notifications.)",
            color = Muted, fontSize = 13.sp
        )
        if (installed.size > 1) {
            SettingTitle("Use for songs", "Which of your apps \"play…\" uses.")
            ChoiceRow {
                Choice("Any", settings.musicApp == "") { settings.musicApp = "" }
                MUSIC_APPS.filter { it.second in installed }.forEach { (key, label, _) ->
                    Choice(label, settings.musicApp == key) { settings.musicApp = key }
                }
            }
        }
    }

    MoreOptions("More music options") {
        SwitchSetting("Album colours in the eyes", "The eyes take on the music's colour.", settings.musicColors) {
            settings.musicColors = it
        }
        SwitchSetting("Show the song's name", "Fades in at the bottom when a song starts.", settings.musicTitle) {
            settings.musicTitle = it
        }
        SwitchSetting("Quieter while we talk", "The music drops right down while you talk to $name.", settings.musicDuck) {
            settings.musicDuck = it
        }
        SwitchSetting(
            "Music gestures",
            "Swipe across the eyes to skip (right to left = next), hold up a hand to pause, 👍 to like.",
            settings.musicGestures
        ) { settings.musicGestures = it }
        SwitchSetting(
            "Dance",
            "Bobs to the beat of any music it hears (and sways, with the neck).",
            settings.musicOn
        ) {
            settings.musicOn = it
            settings.musicDance = it
        }
        SwitchSetting(
            "React to songs",
            "A happy look when a favourite comes on; rarely, a word about it mid-conversation.",
