package com.example.companion2

import androidx.core.content.edit
import android.annotation.SuppressLint
import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalTime
import kotlin.random.Random
import kotlin.concurrent.thread
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.system.exitProcess
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private val tracker = FaceTracker()
    private val mic = Microphone()
    private lateinit var settings: Settings
    private lateinit var gemini: GeminiLive
    private lateinit var wake: WakeWord
    private lateinit var life: InnerLife
    private lateinit var neck: Neck
    private lateinit var heat: HeatWatch
    private lateinit var sounds: Sounds
    private lateinit var weather: Weather
    private lateinit var desk: DeskLink
    private lateinit var screenFinder: ScreenFinder
    private lateinit var gestures: Gestures
    private lateinit var people: People
    private lateinit var calendar: DayCalendar
    private val music = MusicSense()
    // Quick spoken replies to its name ("Yes?"), recorded once in Orbit's voice
    private val replies by lazy { VoiceSamples(applicationContext) }
    @Volatile private var lastPerkAt = 0L  // when the eyes last perked up at what might be its name
    private var quietSince = 0L             // when it last went quiet (for noticing you start talking)
    private lateinit var player: MusicControl  // plays and controls your music
    private var lastSongReaction = 0L
    private var maybeCalledAt = 0L  // when it last heard what might be its name (music dips)
    // Covering the camera with a hand (the quick "quiet!"): how bright it usually is, and
    // how many frames in a row it's been dark
    private var usualBrightness = 0f
    private var darkFrames = 0
    private var lastCovered = 0L
    // Whether the phone can reach the internet (for the "offline" sign)
    @Volatile private var online = true
    private val peopleExecutor = Executors.newSingleThreadExecutor()
    private var lastGestureCheck = 0L
    private var lastPeopleCheck = 0L
    private val eventsWarned = mutableSetOf<Long>()  // calendar events it already gave a heads-up for
    // When you sat down (for "time for a stretch"), and when it last suggested one
    private var sittingSince = System.currentTimeMillis()
    private var lastStretchNudge = 0L
    // A tiny picture of the last camera frame, to notice movement
    private var lastGrid: IntArray? = null
    private lateinit var cameraExecutor: ExecutorService
    private var showSettings by mutableStateOf(false)
    private var showWelcome by mutableStateOf(false)  // the first-time setup
    private var cameraProvider: ProcessCameraProvider? = null

    // Privacy sleep: camera and microphone fully off until you double-tap again
    @Volatile private var asleep = false
    // Privacy sleep: camera and microphone fully off (ordinary sleep keeps a gentle eye out,
    // checking for a face once a second on the phone, so it can wake when you come back)
    @Volatile private var privacy = false
    private var sleptAt = 0L
    private var lastFaceAsleep = 0L   // last time it saw a face while asleep
    @Volatile private var lastFaceCheck = 0L
    // Set when Gemini asks to look: the next camera frame becomes a photo and goes here
    @Volatile private var photoWanted: ((ByteArray?) -> Unit)? = null
    @Volatile private var photoSize = 768f  // longest side; bigger for reading a screen
    // Real photos from the front camera, for "what am I holding?" and "what's on my desk?" (the
    // face-tracking frames are only 640×480: too small to see things properly)
    @Volatile private var frontCapture: ImageCapture? = null
    private var cameraRotation: Int? = null  // which way up the screen was when the front camera started
    // The back camera, switched on for a moment to look at the computer screen
    private var backCapture: ImageCapture? = null
    @Volatile private var backUsedAt = 0L
    // News from coding agents on the computer (through Orbit Desk)
    private lateinit var agents: AgentBridge
    private val updates by lazy { Updates(settings, BuildConfig.VERSION_NAME) }
    private var lastAgentSpeech = 0L

    // Dozing: awake, but nobody has been around for a while and no conversation is open
    private fun dozing() = !asleep && !gemini.active &&
        System.currentTimeMillis() - tracker.lastAround > settings.dozeAfter * 60_000

    // Asks for camera and microphone permission, then starts whatever was allowed
    private val askForPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (asleep) return@registerForActivityResult
            if (results[Manifest.permission.CAMERA] == true) startCamera()
            if (results[Manifest.permission.RECORD_AUDIO] == true) mic.start()
        }

    private fun allowed(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // First of all, so even a crash while starting up is kept (Settings → Device shows it)
        comeBackAfterCrashes()

        // Keep the screen on while the app is open
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Use the whole screen, including beside the camera hole, with no dark strip
        // behind the navigation bar area
        window.attributes.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        // and no see-through dark band where the status bar would be
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        hideSystemBars()

        settings = Settings(this)
        // GLaDOS mode: hanging upside down, so the screen turns over (before anything is drawn;
        // needs the settings, so it comes right after them)
        applyHanging()
        // The detailed log of recent conversations (Settings → Privacy), kept on the phone
        ConvoLog.init(filesDir)
        ConvoLog.enabled = settings.convoLogOn
        // Test builds may fall back to your own key from local.properties; published builds never do
        gemini = GeminiLive(
            settings,
            if (BuildConfig.DEBUG) BuildConfig.GEMINI_API_KEY else "",
            getSystemService(AudioManager::class.java)
        )
        cameraExecutor = Executors.newSingleThreadExecutor()

        // Watches the phone's temperature (checked below)
        heat = HeatWatch(this)
        // Already know each other from before this update: no first wake-up, count from today
        if (!settings.hatched && (settings.userName.isNotBlank() || settings.memoryNotes().isNotEmpty())) {
            settings.hatched = true
            if (settings.firstMet.isBlank()) settings.firstMet = LocalDate.now().toString()
        }
        // Met before the welcome setup existed (on an earlier day): no need to see it
        if (settings.hatched && settings.firstMet.isNotBlank() && settings.firstMet != LocalDate.now().toString()) {
            settings.setupDone = true
        }

        // Its little sounds (made in code), and the weather for the eyes
        sounds = Sounds(settings)
        weather = Weather(settings)
        // Orbit Desk on your computer, so it can look at your screen when you ask
        desk = DeskLink(settings)
        gemini.desk = desk
        // News from coding agents and scripts on the computer, through Orbit Desk
        agents = AgentBridge(settings, desk, ::agentStatus) { news -> runOnUiThread { onAgentNews(news) } }
        agents.start()

        // Its own life: a little homework on its hobby once a day (checked below)
        life = InnerLife(settings) { gemini.key() }

        // The neck (pan/tilt stand over Bluetooth). Its moves are worked out even with no neck
        // connected, so they can be watched on the Neck tab.
        neck = Neck(settings, tracker, gemini, NeckLink(this, settings))
        if (settings.neckOn && neck.link.hasPermission()) neck.link.start()
        screenFinder = ScreenFinder(settings, neck, gemini) { deliver -> snapBack(1280f, deliver) }

        // Keep track of the internet connection, so it can say plainly when it's offline
        watchInternet()

        // Hand gestures, knowing who's who, and the phone's calendar (all on the phone)
        gestures = Gestures(this, settings)
        if (settings.gesturesOn) gestures.prepare()
        people = People(this, settings)
        if (settings.peopleOn) people.prepare()
        people.onMet = { name, _ ->
            runOnUiThread {
                settings.addMoment("Met $name")
                gemini.showExpression("happy")
                if (!gemini.tell("(You've now learned $name's face, so you'll know them next time. Say so in a few happy words.)")) {
                    gemini.status = "Nice to meet you, $name!"
                }
            }
        }
        calendar = DayCalendar(this, settings)
        // Who's here and what's on today, for the conversation
        gemini.extraContext = { aboutPeopleAndDay() + aboutMusic() }

        // Music: what's playing in your music apps (and Spotify on the computer), and controls
        player = MusicControl(this, settings)
        player.start()
        player.onSongChanged = { title, artist -> runOnUiThread { songChanged(title, artist) } }
        gemini.onMusic = { name, args -> musicTool(name, args) }
        // The voice direction test records in stereo, so the usual microphone pauses meanwhile
        neck.voice.onStart = { mic.stop() }
        neck.voice.onStop = { if (!asleep && allowed(Manifest.permission.RECORD_AUDIO)) mic.start() }
        // Weather in words when asked (and in the eyes while it says it); its town is remembered
        gemini.onWeather = { name, args ->
            if (name == "set_location") {
                weather.setTown(args.optString("town"))
            } else {
                // (the eyes zoom in and show it while Orbit talks: see Face)
                weather.report(args.optString("when", "now"))
            }
        }
        handleLink(intent)
        lifecycleScope.launch {
            var last = System.nanoTime()
            while (true) {
                // Done fine-tuning where the screen is (the conversation ended): back to normal
                if (neck.manualAim != null && !gemini.active && !screenFinder.busy && !showSettings) {
                    neck.manualAim = null
                }
                val now = System.nanoTime()
                neck.step(((now - last) / 1_000_000_000f).coerceAtMost(0.2f))
                last = now
                delay(33)
            }
        }

        // Wake word: saying the phrase starts a conversation, like a tap
        wake = WakeWord(this, settings)
        // The start of its name, maybe: drop the music right away so it can hear the rest
        // (it comes back after 3 seconds if that wasn't its name)
        wake.onMaybe = {
            // Sounds like its name: connect early (not facing it, the voice onset didn't count)
            if (!asleep && !gemini.active && gemini.hasKey()) gemini.prewarm()
            runOnUiThread {
                if (player.playing && !gemini.active) {
                    maybeCalledAt = System.currentTimeMillis()
                    player.duck()
                }
                // ...and the eyes perk up already, like a dog's ears (if it wasn't its name, the
                // perk just fades). At most every 3 seconds, so a chatty room doesn't twitch it.
                val now = System.currentTimeMillis()
                if (!showSettings && !asleep && !gemini.active && now - lastPerkAt > 3000) {
                    lastPerkAt = now
                    gemini.showExpression("perk", 900)
                }
            }
        }
        wake.onHeard = {
            runOnUiThread {
                // In settings it just shows it heard you (so you can test it there)
                if (!showSettings && !asleep && !gemini.active && gemini.hasKey()) {
                    tracker.touched()
                    sounds.hushedUntil = 0L  // calling it by name ends a "shh"
                    // The eyes stay calm while it connects, then glide into listening as one smooth
                    // movement (see GeminiLive.listeningGlide): no flash on top of it, which made
                    // two animations fight and the eyes stutter
                    player.duck()
                    // Starts listening straight away: whatever you say next is kept and passed on as
                    // soon as it's connected ("Orby, what time is it?" in one go)
                    val now = System.currentTimeMillis()
                    sounds.repliedAt = now + 2000  // no "listening" chime over you as it connects
                    if (settings.wakeReply) replies.prepareReplies(gemini.key(), settings.voice)
                    gemini.start(fromWakeWord = true, fastEar = wake.fastEarActive)
                    // It only says "Yes?" if you pause after its name (see checkReply)
                    replyLoud = 0
                    replyWantedAt = if (settings.wakeReply) now else 0L
                }
            }
        }
        if (settings.wakeWordOn) wake.prepare()
        // Record the quick replies ("Yes?") in Orbit's voice, if they aren't on the phone yet
        if (settings.wakeWordOn && settings.wakeReply) replies.prepareReplies(gemini.key(), settings.voice)

        // "What am I holding?": hand the next camera frame to Gemini as a photo.
        // If no frame comes (the camera is off), give up after 3 seconds.
        // Screen photos with the back camera (null on phones without one: then the front camera)
        gemini.onScreenPhoto = { deliver ->
            if (settings.screenSpotBack) snapBack(2048f, deliver) else gemini.onLook?.invoke(true, deliver) ?: deliver(null)
        }
        gemini.onLook = { sharp, deliver -> lookPhoto(if (sharp) 1600f else 768f, deliver) }

        // Things you can ask for out loud ("goodnight", "that's all", "louder"…)
        gemini.onCommand = { name, args -> runOnUiThread { voiceCommand(name, args) } }

        if (allowed(Manifest.permission.CAMERA)) startCamera()
        val missing = listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
            .filterNot { allowed(it) }
        if (missing.isNotEmpty()) askForPermissions.launch(missing.toTypedArray())

        // Your voice goes to Gemini whenever a conversation is open
        mic.onSound = { sound, level ->
            gemini.sendSound(sound, level)
            // Just woken by its name: say "Yes?" only if you pause
            if (replyWantedAt != 0L) checkReply(level)
            // Between conversations, listen (on the phone only) for the wake phrase
            if (settings.wakeWordOn && !gemini.active && !asleep) wake.listen(sound)
            // ...and if you start talking while facing it, the eyes perk up straight away: before
            // the wake word is recognised (which takes a moment), so calling its name feels instant
            if (settings.wakeWordOn && !gemini.active && !asleep) noticeVoice(level)
            // ...and for music, to bob along to
            if (settings.musicOn && !gemini.active && !asleep) music.listen(sound)
        }

        // Every 30 seconds: has night started or ended, and is today's homework due?
        // (Homework waits until no conversation is open, and until the phone isn't warm.)
        lifecycleScope.launch {
            while (true) {
                checkNight()
                if (!gemini.active && heat.level == 0 && life.homeworkDue()) life.doHomework()
                checkNudges()
                checkCalendar()
                // Quick replies ("Yes?"): record them as soon as the wake word is on (cheap once done)
                if (settings.wakeWordOn && settings.wakeReply && !gemini.active) {
                    replies.prepareReplies(gemini.key(), settings.voice)
                }
                maybeDaydream()
                // Is there a newer Orbit? (once a day, on its own thread)
                if (settings.updateCheck && System.currentTimeMillis() - settings.lastUpdateCheck > 24 * 3_600_000L) {
                    thread(name = "update-check") { updates.checkIfDue() }
                }
                delay(30_000)
            }
        }

        // Every 10 seconds: is the phone too warm?
        lifecycleScope.launch {
            while (true) {
                heat.check()
                checkHeat()
                delay(10_000)
            }
        }

        // Every second: is a reminder or timer due?
        lifecycleScope.launch {
            while (true) {
                val now = System.currentTimeMillis()
                settings.reminderList().filter { it.first <= now }.forEach { due ->
                    settings.removeReminder(due)
                    remind(due.second)
                }
                // Someone with messages waiting is in front of it: pass them on
                deliverMessages(now)
                // News from agents on the computer, kept until you're back at your desk
                deliverAgentNews()
                // Music: the sleep timer, and quieter only while a conversation is open
                player.tick(now)
                // Dozing for a while with nobody around: it really falls asleep (z's); seeing
                // you or a tap wakes it as usual
                if (settings.sleepAfterDoze > 0f && dozing() &&
                    now - tracker.lastAround > ((settings.dozeAfter + settings.sleepAfterDoze) * 60_000).toLong()
                ) {
                    goToSleep()
                }
                if (gemini.active) player.duck() else if (now - maybeCalledAt > 3000) player.unduck()
                // GLaDOS mode switched on or off: turn the screen over, then the cameras
                applyHanging()
                delay(1000)
            }
        }
        // Looking down at the desk only really works with a neck to tilt the camera
        gemini.canLookDown = { settings.neckOn && neck.link.connected }
        // "Can you see me?": answered from face tracking, never guessed
        gemini.presence = { neck.whereAreThey() }
        gemini.seesThem = { tracker.seesFace() }
        // Turning to look at the computer screen needs the neck and a saved screen spot
        gemini.screenProblem = {
            when {
                !settings.neckOn || !neck.link.connected -> "your neck isn't connected, so you can't turn to the screen"
                !settings.screenSpotSet -> "you don't know where their screen is yet; offer to " +
                    "look for it (find_screen)"
                else -> null
            }
        }

        setContent {
            // A short orbit animation plays first, then the eyes appear
            var intro by remember { mutableStateOf(true) }
            if (intro) {
                LaunchedEffect(Unit) { sounds.play(Sound.WHOOSH, 0.5f) }  // subtle
                Intro(settings) {
                    intro = false
                    when {
                        !settings.hatched -> hatch()  // the very first time: it wakes up and meets you
                        !settings.setupDone -> showWelcome = true  // setup was interrupted: carry on
                    }
                }
            } else {
                // The phone's Back gesture also returns from settings to the eyes
                BackHandler(enabled = showSettings) { closeSettings() }
                BackHandler(enabled = showWelcome) { finishWelcome() }

                if (showWelcome) {
                    Welcome(settings, gemini) { finishWelcome() }
                } else if (showSettings) {
                    SettingsScreen(
                        settings, mic, gemini, wake, life, neck, heat, sounds, weather, desk,
                        gestures, people, calendar, player,
                        onHatch = {
                            closeSettings()
                            hatch(replay = true)
                        },
                        onFindScreen = {
                            closeSettings()
                            findScreen()
                        },
                        onTryMove = { move ->
                            closeSettings()
                            lifecycleScope.launch {
                                delay(700)  // let the eyes appear first
                                gemini.showExpression(move.name, move.ms)
                                for ((at, sound) in move.sounds) {
                                    launch {
                                        delay((at * move.ms).toLong())
                                        sounds.play(sound, 0.45f)
                                    }
                                }
                            }
                        },
                        onClose = { closeSettings() }
                    )
                } else {
                    Face(
                        tracker, mic, gemini, settings, neck, sounds, weather,
                        isAsleep = { asleep },
                        isPrivate = { privacy },
                        isDozing = { dozing() },
                        isNight = { settings.isNight() && !settings.nightSleep },
                        music = music,
                        player = player,
                        isWarm = { heat.level >= 1 },
                        isOffline = { !online },
                        onTap = {
                            val wasDozing = dozing()
                            tracker.touched()
                            sounds.hushedUntil = 0L  // a tap ends a "shh"
                            when {
                                wasDozing -> {}  // the first tap just wakes it from dozing
                                asleep -> {}
                                // Music on: a tap stops it at once (the quickest "quiet!")
                                !gemini.active && player.playing -> quietNow("Music paused  ·  tap again to talk")
                                !gemini.hasKey() -> { showSettings = true }  // needs a key first
                                gemini.active -> gemini.stop()
                                !online -> {  // nothing to talk to: say so plainly
                                    gemini.status = "Offline · no internet"
                                    sounds.play(Sound.END, 0.4f)
                                }
                                else -> {
                                    player.duck()
                                    gemini.start()
                                }
                            }
                        },
                        onDoubleTap = {
                            tracker.touched()
                            if (asleep) wakeUp() else goToSleep()
                        },
                        onLongPress = {
                            tracker.touched()
                            gemini.stop()
                            showSettings = true
                        },
                        onSwipe = { direction -> swiped(direction) }
                    )
                }
            }
        }
    }

    private fun voiceCommand(name: String, args: JSONObject) {
        when (name) {
            "go_to_sleep" -> afterSpeaking { if (!asleep) goToSleep() }
            "privacy_mode" -> afterSpeaking { goToSleep(private = true) }
            "find_screen" -> findScreen()
            "start_focus" -> startFocus(args.optDouble("minutes", 25.0))
            "stop_focus" -> stopFocus()
            "meet_person" -> meetPerson(args.optString("name"))
            "aim_screen" -> aimScreen(args)
            "turn_head" -> neck.turn(args.optString("direction"), args.optString("amount", "more"))
            "save_screen_spot" -> {
                neck.manualAim = null  // the spot is saved as it moves; just let go
                gemini.showExpression("happy")
            }
            "end_conversation" -> afterSpeaking { gemini.stop() }
            "change_volume" -> changeVolume(louder = args.optString("direction") != "down")
            "set_greeting" -> settings.greet = args.optBoolean("on", true)
        }
    }

    // Looks around for the computer screen, then (in conversation) asks you to fine-tune it
    private fun findScreen() {
        if (screenFinder.busy) return
        sounds.play(Sound.TWINKLE, 0.4f)
        screenFinder.find { problem ->
            runOnUiThread {
                val message = if (problem == null) SCREEN_FOUND else screenNotFound(problem)
                if (problem == null) gemini.showExpression("happy")
                when {
                    gemini.tell(message) -> {}
                    gemini.hasKey() -> gemini.start(greet = message)
                    else -> gemini.status = problem ?: "Found your screen"
                }
            }
        }
    }

    // "A bit left", "more up"…: nudge the head and keep the new spot
    private fun aimScreen(args: JSONObject) {
        val (pan, tilt) = neck.manualAim ?: (settings.screenPan to settings.screenTilt)
        val step = if (args.optString("amount") == "more") 10f else 4f
        // With the back camera, they steer where the BACK of the head points: the face turns
        // the opposite way
        val flip = if (settings.screenSpotBack) -1f else 1f
        val (dPan, dTilt) = when (args.optString("direction")) {
            "left" -> -step * flip to 0f
            "right" -> step * flip to 0f
            "up" -> 0f to -step * 0.7f * flip
            "down" -> 0f to step * 0.7f * flip
            else -> 0f to 0f
        }
        val aim = (pan + dPan).coerceIn(-settings.panRange, settings.panRange) to
            (tilt + dTilt).coerceIn(-settings.tiltUp, settings.tiltDown)
        neck.manualAim = aim
        settings.screenPan = aim.first
        settings.screenTilt = aim.second
        settings.screenSpotSet = true
    }

    // Messages for whoever it recognizes (face), said straight away
    private var lastDelivery = 0L
    private fun deliverMessages(now: Long) {
        if (!settings.peopleOn || asleep || !gemini.hasKey() || !online || now - lastDelivery < 30_000) return
        val here = people.current ?: return
        if (now - people.currentAt > 20_000 || settings.messagesFor(here).isEmpty()) return
        lastDelivery = now
        val list = settings.takeMessages(here)
        val text = "($here is here, and there are messages for them. Greet them by name and pass these on " +
            "now, naturally (who from, roughly when): " + list.joinToString(" ") { "From ${it.from}: \"${it.text}\"." } + ")"
        if (!gemini.tell(text)) gemini.start(greet = text)
    }

    private fun hourMinute(at: Long): String =
        java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
            .format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US))

    // Lets Orbit finish its goodnight or goodbye before acting (gives up after 8 seconds)
    private fun afterSpeaking(action: () -> Unit) {
        lifecycleScope.launch {
            delay(800)  // its last words may not have started playing yet
            val giveUpAt = System.currentTimeMillis() + 8000
            while (gemini.speaking() && System.currentTimeMillis() < giveUpAt) delay(200)
            action()
        }
    }

    // Two steps louder or quieter, for both call-style and normal playback
    private fun changeVolume(louder: Boolean) {
        val audio = getSystemService(AudioManager::class.java)
        val direction = if (louder) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        for (stream in listOf(AudioManager.STREAM_VOICE_CALL, AudioManager.STREAM_MUSIC)) {
            repeat(2) { audio.adjustStreamVolume(stream, direction, 0) }
        }
    }

    // The welcome setup is done (or skipped): back to the eyes, and say hello if it can talk
    private fun finishWelcome() {
        showWelcome = false
        settings.setupDone = true
        tracker.touched()
        hideSystemBars()
        if (gemini.hasKey()) {
            gemini.start(greet = FIRST_MEETING)
        } else {
            gemini.status = "Add a key any time: press and hold → Conversation"
        }
    }

    // Appliance mode: if Orbit ever crashes, open it again (but not over and over: if it
    // crashes again within a minute, let it stop so the problem can be seen)
    private fun comeBackAfterCrashes() {
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Log.e("Orbit", "Crashed", error)
            CrashReport.save(filesDir, error, BuildConfig.VERSION_NAME)
            val crashes = getSharedPreferences("orbit_crashes", MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val previous = crashes.getLong("last", 0L)
            saveCrashTime(crashes, now)
            // Starts again by itself (once a minute at most), unless it crashed while starting
            if (::settings.isInitialized && settings.comeBack && now - previous > 60_000) {
                try {
                    startActivity(
                        Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                } catch (_: Exception) {
                }
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } else {
                usual?.uncaughtException(thread, error)
            }
        }
    }

    // Appliance mode: keep Orbit pinned on screen (Android's "pin app"), if switched on.
    // Android shows an "App pinned" message each time an app pins itself, so: only if it isn't
    // pinned already, only once the intro is over and nothing's open on top, and never in test
    // builds run from Android Studio (they relaunch all the time). The switch in settings
    // still pins straight away when you turn it on.
    private var pinLater: kotlinx.coroutines.Job? = null

    private fun pinIfWanted() {
        if (!settings.pinned || BuildConfig.DEBUG) return
        pinLater?.cancel()
        pinLater = lifecycleScope.launch {
            delay(6000)
            val pinning = getSystemService(android.app.ActivityManager::class.java)?.lockTaskModeState
            if (pinning != android.app.ActivityManager.LOCK_TASK_MODE_NONE) return@launch
            if (showSettings || showWelcome) return@launch
            try {
                startLockTask()
            } catch (e: Exception) {
                Log.w("Orbit", "Couldn't pin Orbit", e)
            }
        }
    }

    private fun closeSettings() {
        tracker.touched()
        showSettings = false
        hideSystemBars()  // the keyboard in settings can bring the system bars back
    }

    // Full screen: hide the status bar and navigation bar (swipe from an edge to see them)
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // Android sometimes brings the bars back (after a pop-up or the keyboard); hide them again
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    // Night schedule set to sleep: go to sleep when night starts, wake when it ends
    // (only if it was the schedule that put it to sleep, not a double-tap)
    private var wasNight = false
    private var sleptForNight = false

    private fun checkNight() {
        val night = settings.isNight()
        if (night == wasNight) return
        wasNight = night
        if (night && settings.nightSleep && !asleep) {
            goToSleep()
            sleptForNight = true
        } else if (!night && sleptForNight) {
            sleptForNight = false
            if (asleep) wakeUp()
        }
    }

    // Too hot: sleep until it has cooled down, then wake (only if the heat put it to sleep)
    private var lastHeatLevel = 0
    private var sleptForHeat = false

    private fun checkHeat() {
        val level = heat.level
        if (level == lastHeatLevel) return
        if (level == 2 && !asleep) {
            goToSleep(private = true)  // camera off too, to cool down
            sleptForHeat = true
        } else if (level < 2 && sleptForHeat) {
            sleptForHeat = false
            if (asleep) wakeUp()
        }
        lastHeatLevel = level
    }

    // A reminder or timer is due: wake if asleep, chime, look up, and say what it's for
    private fun remind(what: String) {
        tracker.touched()
        if (asleep) wakeUp()
        val focusDone = what == FOCUS_LABEL
        sounds.play(if (focusDone || what.contains("timer", ignoreCase = true)) Sound.TIMER else Sound.CHIME)
        gemini.showExpression(if (focusDone) "celebrate" else "alert")
        if (focusDone) {
            settings.focusUntil = ""
            settings.addMoment("Finished a focus session")
        }
        val message = if (focusDone) FOCUS_DONE else reminderDue(what)
        when {
            gemini.tell(message) -> {}                      // mid-conversation: it just says it
            gemini.hasKey() -> lifecycleScope.launch {      // after the chime, open a conversation
                delay(1200)
                gemini.start(greet = message)
            }
            else -> gemini.status = "⏰  $what"             // no key: just show it
        }
    }

    // Sleep: eyes shut, microphone off, no conversations. Ordinary sleep keeps checking for a
    // face once a second (on the phone) and wakes when you come back; privacy sleep switches
    // the camera off too and only wakes on a double-tap.
    private fun goToSleep(private: Boolean = false) {
        asleep = true
        privacy = private
        neck.privacy = private
        sleptAt = System.currentTimeMillis()
        lastFaceAsleep = sleptAt  // you're probably right there as it falls asleep
        gemini.stop()
        mic.stop()
        if (private) cameraProvider?.unbindAll()
    }

    private fun wakeUp() {
        asleep = false
        privacy = false
        neck.privacy = false
        if (allowed(Manifest.permission.CAMERA)) startCamera()
        if (allowed(Manifest.permission.RECORD_AUDIO)) mic.start()
    }

    // Listen only while the app is on screen
    override fun onStart() {
        super.onStart()
        if (!asleep && allowed(Manifest.permission.RECORD_AUDIO)) mic.start()
    }

    override fun onResume() {
        super.onResume()
        pinIfWanted()
        player.start()  // in case music access was just allowed
    }

    override fun onStop() {
        super.onStop()
        mic.stop()
        gemini.stop()
    }

    // GLaDOS mode (hanging upside down from a shelf or the ceiling): the screen turns over so the
    // eyes are the right way up. The cameras learn which way up the screen is when they start, so
    // once the screen has turned, they start again (unless the back camera is busy; it restarts the
    // front camera itself when it's done). The neck turns over in Neck.send.
    private fun applyHanging() {
        val wanted = if (settings.glados) ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (requestedOrientation != wanted) requestedOrientation = wanted
        @Suppress("DEPRECATION")
        val rotation = windowManager.defaultDisplay.rotation
        val started = cameraRotation
        if (started != null && started != rotation && backCapture == null) {
            cameraRotation = null
            startCamera()
        }
    }

    // Turns on the front camera and sends each frame to the face detector
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            cameraProvider = provider
            backCapture = null  // the front camera replaces it (unbindAll below)
            frontCapture = null
            cameraRotation = null
            if (asleep && privacy) return@addListener
            val detector = FaceDetection.getClient(
                FaceDetectorOptions.Builder()
                    .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                    .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)  // smiles
                    .build()
            )
            val analysis = ImageAnalysis.Builder()
