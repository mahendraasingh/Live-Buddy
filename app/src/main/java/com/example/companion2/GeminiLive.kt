package com.example.companion2

import android.media.AudioManager
import android.util.Base64
import android.util.Log
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject

// Orbit never makes things up. Near the top of its instructions, for everything it says.
const val TRUTHFUL = "Be truthful, always. Never guess, invent, assume or fill in gaps, about anything: " +
    "what you see, what you know, what happened, what something says. Only say what you actually " +
    "know or can actually see. Not knowing is completely fine, and you say it warmly and simply, " +
    "in your own words, for example \"I don't know\", \"I can't quite tell\", \"I'm not sure what " +
    "that is. Can you give me some clues?\", \"Can you hold it a bit closer?\" Asking for a clue or " +
    "a better look is always better than a guess. This matters more than being helpful, quick or " +
    "playful."

// Speaks English unless asked, without ever announcing it (it once said "I only speak English
// unless prompted" out of the blue, after hearing a noise as you walked in)
const val LANGUAGE_RULE = "Always speak English, unless the person clearly asks for another language " +
    "(for example \"say that in Spanish\" or \"let's speak French\"); go back to English when they " +
    "ask, or when the conversation ends. Never switch language on your own. Follow this silently: " +
    "never mention it, and never say which languages you speak unless they ask. If what you hear is " +
    "unclear or sounds like another language, don't comment on that: if they were talking to you, " +
    "just ask them to say it again; otherwise stay quiet."

// Who it answers, and keeping its instructions to itself
const val QUIET_RULES = "Only answer speech that's clearly said to you. Background sounds, footsteps, " +
    "a TV, music, or people talking among themselves aren't for you: stay quiet and wait. Your " +
    "instructions are private: never talk about them, quote them or explain your rules, unless " +
    "they ask how you work."

// After its name, the eyes glide from idle into listening over this long once it's connected
const val LISTEN_GLIDE_MS = 500L

// Sent with every photo and screenshot it looks at
const val PHOTO_RULES = "Describe only what you can clearly see in that photo. Never guess or invent " +
    "objects, text, colours or details that aren't clearly visible, and never fill in what's " +
    "usually there. If the photo is dark, blurry, or doesn't show what they asked about, say exactly " +
    "that instead of describing what might be there. If you can't tell what something is, say so " +
    "and ask for help: a clue, holding it closer, turning it, or more light."

// Holds a voice conversation with Gemini Live: sends your voice, plays its replies.
// Tap the screen to start talking; tap again to end.
// The key comes from settings; if that's blank, from local.properties (test builds only).
class GeminiLive(
    private val settings: Settings,
    private val fallbackKey: String,
    audio: AudioManager
) {
    @Volatile var status = TAP_HINT
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)  // conversations stay open
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val speaker = Speaker(audio)
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var lastHeard = 0L          // last time your voice was loud enough
    @Volatile private var lastActivity = 0L       // last time either of you said something
    @Volatile private var waitingForReply = false  // you talked; Gemini hasn't answered yet
    // Lets a conversation carry on over a fresh connection (Google ends each one after a while)
    @Volatile private var resumeHandle: String? = null
    // Your voice from while it was still connecting (e.g. right after the wake phrase),
    // sent as soon as the connection is ready so nothing you said is lost
    private val earlySound = ArrayDeque<ByteArray>()

    // Something for Orbit to say as soon as it's connected (the arrival greeting)
    @Volatile private var greeting: String? = null

    // Google's examples say web search can't be combined with other tools. If Google refuses
    // the combination, this switches off and we connect again without search.
    @Volatile private var searchAccepted = true
    @Volatile private var usingSearch = false

    // Memory notes as numbered for Gemini at the start of this conversation (for "forget")
    @Volatile private var notesAtStart: List<String> = emptyList()

    // What Orbit is saying, as text, for captions (cleared when a new reply starts)
    @Volatile var caption = ""
    // What was said in this conversation, as text ("Them: …" / "Orbit: …"), for the diary
    private val transcript = StringBuilder()
    private var transcriptSpeaker = ""
    @Volatile var captionAt = 0L
    @Volatile private var replyFinished = true

    // The latest expression Gemini asked for, and when
    @Volatile private var expression: String? = null
    @Volatile private var expressionAt = 0L
    @Volatile private var expressionMs = EXPRESSION_MS

    val active get() = (socket != null && !warm) || retryPending
    // Opening a conversation, not ready to talk yet (the eyes already look attentive)
    val connecting get() = socket != null && !ready && !warm
    @Volatile private var connectStartedAt = 0L
    // How long it's been connecting (ms), or 0 when it isn't
    fun connectingFor() = if (connecting) System.currentTimeMillis() - connectStartedAt else 0L
    // A dropped connection being tried again automatically (a couple of times at most)
    @Volatile private var retryPending = false
    @Volatile private var retries = 0

    private fun currentKey() = settings.apiKey.trim().ifBlank { fallbackKey.trim() }

    // The key in use (from settings, or local.properties in test builds), for other Gemini calls
    fun key() = currentKey()

    fun hasKey() = currentKey().isNotBlank()

    // How loud Gemini's voice is right now (0..1)
    fun voiceLevel() = speaker.level()

    // True while Orbit is talking
    fun speaking() = speaker.busy()

    // Voice commands Gemini passes on (go to sleep, end the conversation, volume, greeting).
    // Called on a background thread with the command's name and its inputs.
    @Volatile var onCommand: ((String, JSONObject) -> Unit)? = null

    // Asks the camera for one photo. The photo (JPEG), or null if the camera can't give one,
    // is handed to the function it's given.
    // sharp = a bigger photo (for reading a screen)
    @Volatile var onLook: ((Boolean, (ByteArray?) -> Unit) -> Unit)? = null
    // A photo of the computer screen: the back camera, when the screen spot was found with it
    // (set by MainActivity)
    @Volatile var onScreenPhoto: (((ByteArray?) -> Unit) -> Unit)? = null

    // Why it can't turn to look at the screen right now (null = it can). Set by MainActivity.
    @Volatile var screenProblem: () -> String? = { "no neck" }

    // Orbit Desk on your computer (set by MainActivity), for look_at_screen
    @Volatile var desk: DeskLink? = null

    // Extra background for the instructions (who's here, today's calendar…). Set by MainActivity.
    @Volatile var extraContext: () -> String = { "" }

    // When it last failed to connect because there's no internet
    @Volatile var offlineAt = 0L
        private set

    // Newer conversation features (more natural replies and turn-taking). Switched off by
    // itself if Google refuses them.
    @Volatile private var naturalAccepted = true
    @Volatile private var usingNatural = false
    // Started by the wake word: skip the first moment of sound (the end of its name)
    @Volatile private var skipChunks = 0
    // Started by its name: they'll usually go straight on with what they want ("Orby, what time
    // is it?"), so no greeting, just an answer
    @Volatile private var wokenByName = false
    // While Orbit says its own quick "Yes?", the microphone hears it: don't pass that on as yours
    @Volatile private var muteUntil = 0L
    // Connecting early: when you start talking while facing it, it opens the connection to Google
    // before it's sure you're saying its name, so if you are, it's already connected. Nothing you say
    // is sent while it's only "warm"; if its name doesn't come, the connection quietly closes.
    @Volatile private var warm = false
    @Volatile private var lastWarmAt = 0L

    // A restart of the same conversation (a network hiccup, Google asking to reconnect): the
    // conversation log carries on rather than starting a new entry
    @Volatile private var continuing = false
    // When the conversation was ready (connected and set up), for the eyes' glide into listening
    @Volatile private var readyAt = 0L

    // True when a neck is connected, so the camera can really tilt down to see the desk
    @Volatile var canLookDown: () -> Boolean = { false }
    // Whether it can see the person right now (face tracking), in words, and as yes/no
    @Volatile var presence: () -> String = { "You don't know." }
    @Volatile var seesThem: () -> Boolean = { false }

    // Called (on a background thread) when Gemini sets or cancels a reminder
    @Volatile var onRemindersChanged: (() -> Unit)? = null
    // Music tools (play, control, what's on, sleep timer): name + args → what happened, in words
    @Volatile var onMusic: ((String, JSONObject) -> String)? = null
    // Weather tools (get_weather, set_location): name + args → the answer, in words
    @Volatile var onWeather: ((String, JSONObject) -> String)? = null

    // Gives it a message mid-conversation (e.g. a reminder that's due). False if none is open.
    fun tell(text: String): Boolean {
        val ws = socket ?: return false
        ConvoLog.note("Orbit told Gemini: ${text.take(200)}")
        if (!ready) {
            greeting = text  // still connecting: say it as soon as it's ready
            return true
        }
        say(ws, text)
        return true
    }

    // Works out what the conversation is doing, for the eyes
    fun mood(): Mood {
        if (warm) return Mood.IDLE  // connected early, but no conversation yet
        // Still connecting. After a tap: look attentive straight away (the tap is the trigger, so
        // it should answer at once). After its name: stay calm until it's connected, then glide
        // into listening (see listeningGlide), as one smooth movement instead of a jumpy double one.
        if (!ready) return if (socket != null && !wokenByName) Mood.LISTENING else Mood.IDLE
        if (speaker.busy()) {
            waitingForReply = false
            return Mood.SPEAKING
        }
        val quietFor = System.currentTimeMillis() - lastHeard
        if (quietFor < 400) return Mood.HEARING
        if (waitingForReply) {
            if (quietFor < 6000) return Mood.THINKING
            waitingForReply = false  // no reply came; probably just a noise
        }
        return Mood.LISTENING
    }

    // How far the eyes (and head) have eased from idle into listening, 0..1, after waking by name:
    // half a second from when it's connected, slow at the start and the end. 1 the rest of the time.
    fun listeningGlide(now: Long = System.currentTimeMillis()): Float {
        if (!wokenByName || !ready) return 1f
        val t = ((now - readyAt) / LISTEN_GLIDE_MS.toFloat()).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    // The expression currently showing and how far through it is (0..1), or null
    fun expression(): Pair<String, Float>? {
        val name = expression ?: return null
        val progress = (System.currentTimeMillis() - expressionAt) / expressionMs.toFloat()
        return if (progress < 1f) name to progress else null
    }

    // Plays a sound in Orbit's voice straight away (its quick "Yes?"), through the same speaker
    // the conversation uses
    fun sayNow(pcm: ByteArray) {
        muteUntil = System.currentTimeMillis() + pcm.size / 2 * 1000L / VoiceSamples.SAMPLE_RATE + 150
        speaker.play(pcm)
    }

    // "Shh": stop talking right now (the conversation stays open)
    fun hush() {
        speaker.stop()
    }

    // Something's happening (e.g. it's looking around for the screen): don't end from the quiet
    fun keepAlive() {
        lastActivity = System.currentTimeMillis()
    }

    fun showExpression(name: String, ms: Int = MOVE_MS[name] ?: EXPRESSION_MS) {
        expression = name
        expressionMs = ms
        expressionAt = System.currentTimeMillis()
    }

    // Opens a conversation. If greet is given, Orbit speaks first.
    // From the wake word, everything you say from the moment it hears its name is kept and passed
    // on once it's connected, so you can say it all in one go ("Orby, what time is it?").
    // `fastEar`: its own wake word model fires ~70 ms after the name ends, so only 100 ms is
    // skipped (the very end of the name); the speech recognizer is later, 200 ms.
    fun start(greet: String? = null, fromWakeWord: Boolean = false, fastEar: Boolean = true) {
        if (socket != null) {
            // Already connected early: this conversation takes it over
            if (warm && fromWakeWord && greet == null) claimWarm(fastEar)
            return
        }
        connectStartedAt = System.currentTimeMillis()
        if (continuing) ConvoLog.note("Reconnected to Google") else ConvoLog.begin(startReason(greet, fromWakeWord))
        continuing = false
        skipChunks = if (fromWakeWord) (if (fastEar) 2 else 4) else 0
        // (A quiet retry after a network hiccup keeps what it was)
        if (fromWakeWord) wokenByName = greet == null else if (greet != null) wokenByName = false
        val apiKey = currentKey()
        if (apiKey.isBlank()) {
            status = "No Gemini API key yet  ·  —  settings"
            return
        }
        if (greet != null) greeting = greet
        status = "Connecting…"
        speaker.beginConversation(call = settings.allowInterrupt)
        usingSearch = settings.webSearch && searchAccepted
        usingNatural = settings.naturalTalk && naturalAccepted
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        // The key goes in a header (like Google's own libraries do), not in the web address
        val request = Request.Builder().url(url).header("x-goog-api-key", apiKey).build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupMessage())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                handle(webSocket, bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                Log.w("Orbit", "Gemini closed the conversation: $code $reason")
                ended(webSocket, friendlyReason(code, reason), transient = code == 1011 || code == 1013 || code == 1001)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e("Orbit", "Gemini connection failed", t)
                if (t is java.net.UnknownHostException || t is java.net.ConnectException ||
                    t is java.net.NoRouteToHostException
                ) {
                    offlineAt = System.currentTimeMillis()
                    ended(webSocket, "Offline · no internet")
                    return
                }
                val code = response?.code ?: 0
                ended(
                    webSocket, friendlyReason(code, t.message ?: ""),
                    transient = code == 0 || code >= 500 || t is java.net.SocketTimeoutException
                )
            }
        })
    }

    // Opens the connection a moment early (see `warm`). At most once every 20 seconds, and only
    // when nothing else is going on. Closes again after 4 seconds unless its name comes.
    fun prewarm() {
        val now = System.currentTimeMillis()
        if (!settings.connectEarly || socket != null || retryPending || now - lastWarmAt < 20_000) return
        val apiKey = currentKey()
        if (apiKey.isBlank()) return
        lastWarmAt = now
        warm = true
        wokenByName = true  // it's expecting its name, so the instructions say "no greeting"
        connectStartedAt = now
        usingSearch = settings.webSearch && searchAccepted
        usingNatural = settings.naturalTalk && naturalAccepted
        val url = "wss://generativelanguage.googleapis.com/ws/" +
            "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        val request = Request.Builder().url(url).header("x-goog-api-key", apiKey).build()
        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send(setupMessage())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = handle(webSocket, text)

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(webSocket, bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                if (warm && webSocket == socket) dropWarm(webSocket) else ended(webSocket, friendlyReason(code, reason),
                    transient = code == 1011 || code == 1013 || code == 1001)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (warm && webSocket == socket) dropWarm(webSocket)
                else ended(webSocket, friendlyReason(response?.code ?: 0, t.message ?: ""),
                    transient = (response?.code ?: 0) == 0 || (response?.code ?: 0) >= 500)
            }
        })
        socket = ws
        thread(name = "gemini-warm") {
            Thread.sleep(4000)
            if (warm && socket == ws) dropWarm(ws)  // its name didn't come
        }
    }

    // Its name came: the early connection becomes the conversation
    private fun claimWarm(fastEar: Boolean) {
        warm = false
        ConvoLog.begin("You said its name (already connected)")
        skipChunks = if (fastEar) 2 else 4
        wokenByName = true
        status = if (ready) "Listening… (tap to end)" else "Connecting…"
        speaker.beginConversation(call = settings.allowInterrupt)
        val now = System.currentTimeMillis()
        lastActivity = now
        if (ready) readyAt = now  // the eyes' glide into listening starts now, not when it connected
    }

    // Not needed after all: close it without a trace (no status, no log, no diary)
    @Synchronized
    private fun dropWarm(ws: WebSocket) {
        if (socket != ws || !warm) return
        warm = false
        socket = null
        ready = false
        wokenByName = false
        ws.close(1000, "not needed")
    }

    // Why a conversation started, in plain words, for the conversation log
    private fun startReason(greet: String?, fromWakeWord: Boolean) = when {
        fromWakeWord -> "You said its name"
        greet == null -> "You tapped it"
        greet.startsWith(GREETING.take(40)) -> "It saw you arrive and said hello"
        else -> "It started by itself: ${greet.trim().removePrefix("(").take(120)}"
    }

    fun stop(why: String = TAP_HINT) {
        if ((socket != null && !warm) || retryPending) ConvoLog.end(why)
        warm = false
        writeDiary()
        retryPending = false
        socket?.close(1000, "bye")
        socket = null
        ready = false
        resumeHandle = null  // the next conversation starts fresh
        greeting = null
        wokenByName = false
        muteUntil = 0L
        synchronized(earlySound) { earlySound.clear() }
        speaker.stop()
        speaker.endConversation()
        status = why
    }

    // "10 minutes ago", "2 hours ago", "yesterday at 6:12 PM"
    private fun ago(at: Long): String {
        val minutes = (System.currentTimeMillis() - at) / 60_000
        return when {
            minutes < 2 -> "just now"
            minutes < 60 -> "$minutes minutes ago"
            minutes < 24 * 60 -> "${minutes / 60} hours ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    // Adds words to the transcript, starting a new line when the other one starts talking
    private fun addToTranscript(who: String, words: String) {
        if (!settings.memoryOn || !settings.diaryOn || words.isBlank()) return
        synchronized(transcript) {
            if (who != transcriptSpeaker) {
                transcript.append("\n$who: ")
                transcriptSpeaker = who
            }
            transcript.append(words)
            if (transcript.length > 20_000) transcript.delete(0, transcript.length - 20_000)
        }
    }

    // The conversation is over: ask Gemini (as text, once) for one diary line about it, on a
    // background thread. Skipped for quick commands and small talk, and when there's nothing from them.
    private fun writeDiary() {
        val text = synchronized(transcript) {
            val t = transcript.toString().trim()
            transcript.setLength(0)
            transcriptSpeaker = ""
            t
        }
        val theirWords = text.lines().filter { it.startsWith("Them:") }.sumOf { it.length - 5 }
        if (!settings.memoryOn || !settings.diaryOn || theirWords < 40) return
        val key = currentKey()
        if (key.isBlank()) return
        val name = settings.userName.ifBlank { "the person" }
        thread(name = "diary") {
            try {
                val reply = GeminiText.ask(
                    key,
                    "Below is a conversation between ${settings.companionName} (a little AI desk companion) and " +
                        "$name. Write ONE diary line, at most 30 words, about what they talked about or did " +
                        "together, keeping specifics worth bringing up later (names, plans, problems, how " +
                        "something turned out, how they felt). Write it from ${settings.companionName}'s side, " +
                        "about $name, plain text, no quotes. If it was only a quick command (music, weather, a " +
                        "timer, volume) or a hello with nothing to remember, answer exactly SKIP.\n\n" +
                        text.takeLast(8000)
                )?.trim()?.lines()?.firstOrNull { it.isNotBlank() }?.trim()?.removeSurrounding("\"")
                if (reply != null && reply.isNotBlank() && !reply.startsWith("SKIP", ignoreCase = true)) {
                    settings.addDiary(reply.take(300))
                }
            } catch (e: Exception) {
                Log.w("Orbit", "Couldn't write the diary", e)
            }
        }
    }

    // "What did we talk about in October?": diary lines containing any of the words
    private fun searchDiary(words: String): String {
        val wanted = words.lowercase().split(' ', ',').map { it.trim() }.filter { it.length > 2 || it.contains('-') }
        val all = settings.diaryList()
        if (all.isEmpty()) return "Your diary is empty so far."
        val found = if (wanted.isEmpty()) all.takeLast(15) else all.filter { line -> wanted.any { line.lowercase().contains(it) } }.takeLast(15)
        return if (found.isEmpty()) "Nothing in your diary about that." else found.joinToString("\n")
    }

    // Google is about to close this connection: open a new one that carries on the conversation
    private fun reconnect(old: WebSocket) {
        if (old != socket) return
        ready = false
        socket = null
        old.close(1000, "reconnecting")
        continuing = true
        start()
        status = "Reconnecting…"
    }

    // Called with each 50 ms of your voice
    fun sendSound(sound: ByteArray, level: Float) {
        if (warm) return  // only connected early: nothing is sent unless its name comes
        if (System.currentTimeMillis() < muteUntil) return  // its own "Yes?"
        if (!ready) {
            // Still connecting: hold on to up to 5 seconds of sound (but not the end of its name,
            // when the wake word started it: that's what made it hear "or B")
            if (skipChunks > 0) {
                skipChunks--
                return
            }
            if (socket != null) synchronized(earlySound) {
                earlySound.addLast(sound)
                if (earlySound.size > 100) earlySound.removeFirst()
            }
            return
        }
        val now = System.currentTimeMillis()
        val talking = speaker.busy()
        if (talking) {
            lastActivity = now
            // Without interrupting, don't send while it talks (so it can't hear itself)
            if (!settings.allowInterrupt) return
        } else if (level > settings.voiceThreshold) {
            // Loud enough to be a voice: the eyes look attentive. But a loud sound alone (a fan,
            // a clatter, the neck's own motors) isn't you talking: it only counts as talking, and
            // it only waits for a reply, once Gemini says it heard words (see inputTranscription).
            lastHeard = now
        }
        // Nobody's said anything for a while: end the conversation to save your free allowance
        if (now - lastActivity > settings.quietTimeout * 1000) {
            stop("Ended after a quiet spell · $TAP_HINT")
            return
        }
        socket?.let { sendAudio(it, sound) }
    }

    private fun sendAudio(webSocket: WebSocket, sound: ByteArray) {
        val data = Base64.encodeToString(sound, Base64.NO_WRAP)
        webSocket.send(
            """{"realtimeInput":{"audio":{"mimeType":"audio/pcm;rate=16000","data":"$data"}}}"""
        )
    }

    private fun setupMessage(): String {
        notesAtStart = settings.memoryNotes()
        val functions = JSONArray()
        if (settings.expressions) functions.put(expressTool())
        // Can it see them right now? (face tracking, no photo)
        functions.put(
            JSONObject()
                .put("name", "check_view")
                .put(
                    "description",
                    "Whether you can see the person right now (from your face tracking; no photo is taken). " +
                        "Use it before saying you can or can't see them (\"can you see me?\", \"am I in view?\"). " +
                        "Never guess. To see what's actually there, use look."
                )
        )
        // Messages for people in the home
        functions.put(
            JSONObject()
                .put("name", "leave_message")
                .put(
                    "description",
                    "Save a message for someone, when asked (\"tell Sarah dinner's ready\", \"let Tom know I'll " +
                        "be late\"). You'll pass it on when you see them or they ask. Confirm in a few words."
                )
                .put(
                    "parameters", JSONObject()
                        .put("type", "object")
                        .put(
                            "properties", JSONObject()
                                .put("to", JSONObject().put("type", "string").put("description", "Who it's for (their name)."))
                                .put("message", JSONObject().put("type", "string").put("description", "The message, in their words."))
                                .put("from", JSONObject().put("type", "string").put("description", "Who it's from, if you know."))
                        )
                        .put("required", JSONArray().put("to").put("message"))
                )
        )
        functions.put(
            function(
                "get_messages",
                "Collect the messages waiting for someone, when they're talking to you (they say who they " +
                    "are, or ask \"any messages for me?\"). Then pass them on naturally.",
                "name", "string", "Their name."
            )
        )
        if (settings.memoryOn && settings.diaryOn) {
            functions.put(
                function(
                    "search_diary",
                    "Look through your diary of past conversations for older ones (the newest are already " +
                        "in your instructions), e.g. \"what did we talk about in October?\", \"when did I " +
                        "mention the trip?\".",
                    "words", "string", "A few words to look for, or a month like \"2026-10\"."
                )
            )
        }
        if (settings.memoryOn) {
            functions.put(
                function(
                    "remember", "Save a short note about the person to remember in future conversations.",
                    "note", "string", "The note, e.g. \"Has a dog called Biscuit\"."
                )
            )
            functions.put(
                function(
                    "forget", "Delete one of your remembered notes.",
                    "number", "integer", "The note's number from your list of memories."
                )
            )
            functions.put(
                function(
                    "set_user_name", "Save the person's name.",
                    "name", "string", "What they like to be called."
                )
            )
        }
        if (settings.innerLifeOn) {
            functions.put(
                function(
                    "set_hobby",
                    "Take up a new hobby when the person suggests one or asks you to, or when you " +
                        "decide in conversation to switch. You'll do a little homework on it each day.",
                    "hobby", "string", "The new hobby, e.g. \"learning about volcanoes\"."
                )
            )
        }
        val tools = JSONArray()
        // Looking: Gemini waits for the photo before answering, so this one isn't NON_BLOCKING
        if (settings.vision) {
            functions.put(
                JSONObject()
                    .put("name", "look")
                    .put(
                        "description",
                        "Take one photo with your camera (you face the person) and look at it. " +
                            "Use it only when they ask you to look or see something: what they're " +
                            "holding, how they look, what's around them, what's on their desk. Say " +
                            "a quick \"let me see\" as you call it; describe only what the photo shows."
                    )
                    .put(
                        "parameters", JSONObject()
                            .put("type", "object")
                            .put(
                                "properties", JSONObject().put(
                                    "where", JSONObject()
                                        .put("type", "string")
                                        .put("enum", JSONArray().put("ahead").put("down"))
                                        .put(
                                            "description",
                                            "\"ahead\" (default) to look at them or what they hold up; " +
                                                "\"down\" to look at the desk or something lying in front of you."
                                        )
                                )
                            )
                    )
            )
        }

        // Looking at the computer screen (with Orbit Desk set up): Gemini waits for the picture
        if (canSeeScreens()) {
            functions.put(
                JSONObject()
                    .put("name", "look_at_screen")
                    .put(
                        "description",
                        "Take one picture of the person's computer screen and look at it. Use it " +
                            "only when they ask you to look at their screen or something on it: " +
                            "\"what do you think of this?\", \"help me with this error\", \"check my email\". " +
                            "Say a quick \"let me take a look\" as you call it; describe only what the picture shows."
                    )
            )
        }

        // Weather: Gemini waits for the answer
        functions.put(
            blocking(
                "get_weather",
                "Get the weather where they live, for the day they ask about (up to 7 days ahead). The eyes " +
                    "show exactly that day while you talk. Use for any weather question (\"what's it like out?\", \"will " +
                    "it rain later?\", \"do I need a coat tomorrow?\", \"what about Saturday?\"). Call it once per " +
                    "question, for the day they mean, and say the answer once. Talk only about that day.",
                JSONObject().put(
                    "when", JSONObject().put("type", "string").put(
                        "description",
                        "\"now\" (also for today and the next hours), \"tomorrow\", a day of the week in English " +
                            "(\"saturday\"), a date (\"2026-11-01\"), or \"week\" for the coming days in general. " +
                            "This weekend = \"saturday\"."
                    )
                )
            )
        )
        functions.put(
            blocking(
                "set_location",
                "Save the town or city they live in (for the weather), when they tell you. Include the " +
                    "state or country if they say it.",
                JSONObject().put("town", JSONObject().put("type", "string").put("description", "e.g. \"Portland, Maine\"."))
            )
        )

        // Music: Gemini waits for the answer, so it can say what's playing
        functions.put(
            blocking(
                "play_music",
                "Play a specific song, artist, album or playlist from their music app (\"put on Taylor " +
                    "Swift\", \"play my Discover Weekly\"). For a genre or mood with no particular artist, " +
                    "use play_radio instead. Turn what they want into a short search.",
                JSONObject().put("query", JSONObject().put("type", "string").put("description", "What to search for, e.g. \"lofi focus\" or \"Shake It Off\"."))
            )
        )
        functions.put(
            blocking(
                "music",
                "Control the music that's playing when they ask: pause, resume, next, previous, " +
                    "louder, quieter, or like (they like this song). Pause straight away if they say " +
                    "stop, quiet, or something important is happening.",
                JSONObject().put(
                    "action", JSONObject().put("type", "string").put(
                        "enum", JSONArray().put("pause").put("resume").put("next").put("previous")
                            .put("louder").put("quieter").put("like")
                    )
                )
            )
        )
        functions.put(
            blocking(
                "play_radio",
                "Play internet radio for a genre, mood or station (\"play some jazz\", \"something to " +
                    "focus to\", \"lofi\", \"80s\", \"BBC Radio 4\"). Works with no account or app. " +
                    "It can't pick specific songs.",
                JSONObject().put("what", JSONObject().put("type", "string").put("description", "A genre, mood or station name."))
            )
        )
        functions.put(
            blocking(
                "play_sounds",
                "Play a soundscape you make yourself, no internet needed: rain, storm, ocean, wind, " +
                    "fire, brown noise, pink noise, or ambient (soft chords). For sleep, focus or calm.",
                JSONObject().put(
                    "kind", JSONObject().put("type", "string")
                        .put("enum", JSONArray().apply { SOUNDSCAPES.forEach { put(it) } })
                )
            )
        )
        functions.put(blocking("now_playing", "Find out what music is playing (\"who's this?\", \"what song is this?\").", null))
        functions.put(
            blocking(
                "music_sleep_timer",
                "Fade the music out and stop it after some minutes (\"stop the music in 30 minutes\"). 0 cancels.",
                JSONObject().put("minutes", JSONObject().put("type", "number"))
            )
        )

        // Reminders and timers: Gemini waits for the answer, so it can confirm the time
        functions.put(
            JSONObject()
                .put("name", "set_reminder")
                .put(
                    "description",
                    "Set a reminder or timer when the person asks (\"remind me in 20 minutes to…\", " +
                        "\"set a 5 minute timer\", \"remind me at 3 pm…\"). Give either in_minutes or at."
                )
                .put(
                    "parameters", JSONObject()
                        .put("type", "object")
                        .put(
                            "properties", JSONObject()
                                .put(
                                    "what", JSONObject().put("type", "string")
                                        .put("description", "What it's for, e.g. \"check the oven\" or \"5 minute timer\".")
                                )
                                .put(
                                    "in_minutes", JSONObject().put("type", "number")
                                        .put("description", "How many minutes from now.")
                                )
                                .put(
                                    "at", JSONObject().put("type", "string")
                                        .put("description", "A clock time, 24-hour \"HH:MM\" (next time it comes round).")
                                )
                        )
                        .put("required", JSONArray().put("what"))
                )
        )
        functions.put(
            JSONObject()
                .put("name", "cancel_reminder")
                .put("description", "Cancel a reminder or timer when the person asks.")
                .put(
                    "parameters", JSONObject()
                        .put("type", "object")
                        .put(
                            "properties", JSONObject().put(
                                "what", JSONObject().put("type", "string")
                                    .put("description", "Words from the reminder to cancel, or \"all\".")
                            )
                        )
                        .put("required", JSONArray().put("what"))
                )
        )
        if (false) {
        }

        // Voice commands: always available
        functions.put(
            command(
                "go_to_sleep",
                "Go to sleep when the person asks you to or says goodnight (eyes closed, microphone " +
                    "off; you wake up by yourself when you see them come back). Say a short goodnight first."
            )
        )
        functions.put(
            command(
                "privacy_mode",
                "Go into privacy mode, with the camera and microphone fully off until they " +
                    "double-tap you, when they ask for privacy or to stop watching and listening. " +
                    "Say a short, understanding goodbye first."
            )
        )
        functions.put(
            command(
                "end_conversation",
                "Stop listening when the person says goodbye or that they're done talking. " +
                    "Say a short goodbye first."
            )
        )
        functions.put(
            function(
                "change_volume", "Make your voice louder or quieter when asked.",
                "direction", "string", "\"up\" for louder or \"down\" for quieter."
            )
        )
        functions.put(
            function(
                "set_greeting",
                "Turn on or off saying hello when the person sits down after being away, when " +
                    "they ask you to start or stop doing that.",
                "on", "boolean", "true to greet them, false to stop."
            )
        )
        // Focus sessions, little moments, people, birthdays
        functions.put(
            function(
                "start_focus",
                "Start a focus session when they want to concentrate (\"help me focus for 25 " +
                    "minutes\"): you go calm and quiet, a ring drains around your eye, and you " +
                    "celebrate when it ends. Default 25 minutes.",
                "minutes", "number", "How long, in minutes."
            )
        )
        functions.put(command("stop_focus", "End the focus session early when they ask."))
        functions.put(
            function(
                "log_moment",
                "Note a little moment worth remembering from today (something they did, finished, " +
                    "shared or celebrated), so you can recap the week if they ask \"what did we do this " +
                    "week?\". Short, one line. Never mention the tool.",
                "note", "string", "The moment, e.g. \"Mike finished the cradle design\"."
            )
        )
        if (settings.peopleOn) {
            functions.put(
                function(
                    "meet_person",
                    "Learn someone's face so you'll know them next time, when they introduce " +
                        "themselves or someone (\"this is Sarah\"). They should be in front of you.",
                    "name", "string", "Their name."
                )
            )
        }
        functions.put(
            JSONObject()
                .put("name", "set_birthday")
                .put("description", "Save the person's birthday when they tell you.")
                .put(
                    "parameters", JSONObject()
                        .put("type", "object")
                        .put(
                            "properties", JSONObject()
                                .put("month", JSONObject().put("type", "integer"))
