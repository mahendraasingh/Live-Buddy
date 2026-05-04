package com.example.companion2

import androidx.core.graphics.get
import androidx.core.graphics.scale
import androidx.core.net.toUri
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.service.notification.NotificationListenerService
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationManagerCompat
import java.time.LocalDate
import java.time.LocalTime
import kotlin.concurrent.thread

// Android only lets an app see and control other apps' music if it has "Notification access".
// This (empty) listener is what that permission is granted to; Orbit never reads notifications.
class MusicListener : NotificationListenerService()

// The music apps Orbit knows by name ("" = whichever is around)
val MUSIC_APPS = listOf(
    Triple("", "Any", null as String?),
    Triple("spotify", "Spotify", "com.spotify.music"),
    Triple("youtube", "YouTube Music", "com.google.android.apps.youtube.music"),
    Triple("amazon", "Amazon Music", "com.amazon.mp3"),
    Triple("apple", "Apple Music", "com.apple.android.music"),
    Triple("deezer", "Deezer", "deezer.android.app"),
    Triple("tidal", "Tidal", "com.aspiro.tidal"),
    Triple("pandora", "Pandora", "com.pandora.android"),
    Triple("soundcloud", "SoundCloud", "com.soundcloud.android")
)

// Orbit plays your music: sees what's playing in any music app on the phone (Spotify, YouTube
// Music…), controls it, starts music by search, lowers it while you talk, fades it out on a
// sleep timer, and keeps a small memory of what you play. Spotify on your computer is handled
// by SpotifyConnect and joined in here, so the rest of Orbit doesn't need to care where it plays.
class MusicControl(private val context: Context, private val settings: Settings) {
    private val handler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val sessions = context.getSystemService(MediaSessionManager::class.java)
    private val listener = ComponentName(context, MusicListener::class.java)
    val spotify = SpotifyConnect(settings).also { it.onSong = { t, a -> songStarted(t, a) } }
    // Orbit's own radio and soundscapes (no account, no app)
    val orbit = OrbitAudio(context).also {
        it.onStarted = { name, kind -> songStarted(name, if (kind == "radio") "radio" else "Orbit sounds") }
    }

    // What's playing on the phone right now
    @Volatile var title = ""
        private set
    @Volatile var artist = ""
        private set
    @Volatile var appName = ""
        private set
    @Volatile private var phonePlaying = false
    @Volatile private var phoneColor: Int? = null
    private var controller: MediaController? = null
    // Called when a new song starts: (title, artist)
    @Volatile var onSongChanged: ((String, String) -> Unit)? = null

    // Music is playing somewhere Orbit controls (the phone, or Spotify on the computer)
    val playing get() = phonePlaying || spotify.playing || orbit.playing
    // The album art's main colour, for the eyes (null = none, or too grey to use)
    val color: Int? get() = when {
        phonePlaying -> phoneColor
        spotify.playing -> spotify.color
        orbit.playing -> orbit.color
        else -> phoneColor
    }

    // Orbit's own radio or soundscape is what's on (or paused), not a music app
    private fun ownAudio() = orbit.kind.isNotEmpty() && !phonePlaying && !spotify.playing

    // The music apps on this phone that Orbit knows by name
    fun installedApps(): List<String> = MUSIC_APPS.filter { (_, _, pkg) -> pkg != null && isInstalled(pkg) }.map { it.second }

    fun isInstalled(pkg: String) = context.packageManager.getLaunchIntentForPackage(pkg) != null

    // Linking a music account: open the app (to sign in), or its Play Store page to get it
    fun openOrGet(pkg: String) {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=$pkg".toUri())
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // Sleep timer: when to stop (0 = off), and the volume to put back afterwards
    @Volatile var stopAt = 0L
        private set
    private var volumeBeforeFade = -1
    // Lowered while you talk to Orbit: the volume to put back (-1 = not lowered)
    private var volumeBeforeDuck = -1
    private var duckedTo = -1
    private var rampTo = -1  // coming back up after a duck: the volume it's heading for

    fun hasAccess() = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    // Android's page for granting "Notification access"
    fun askAccess() {
        context.startActivity(
            Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list) }
    private var watching = false

    // Starts following the music apps (call again after access is granted)
    fun start() {
        spotify.startWatching()  // (Spotify on the computer doesn't need Notification access)
        if (watching || !hasAccess()) return
        try {
            sessions.addOnActiveSessionsChangedListener(sessionsChanged, listener, handler)
            watching = true
            pick(sessions.getActiveSessions(listener))
        } catch (e: SecurityException) {
            Log.w("Orbit", "No access to music apps yet", e)
        }
    }

    fun stop() {
        orbit.stop()
        if (watching) sessions.removeOnActiveSessionsChangedListener(sessionsChanged)
        watching = false
        controller?.unregisterCallback(callback)
        controller = null
        spotify.stopWatching()
    }

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = read()
        override fun onPlaybackStateChanged(state: PlaybackState?) = read()
        override fun onSessionDestroyed() {
            controller = null
            phonePlaying = false
        }
    }

    // Follows the music app that's playing (or the most recent one)
    private fun pick(list: List<MediaController>?) {
        val best = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list?.firstOrNull()
        if (best?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(callback)
            controller = best
            best?.registerCallback(callback, handler)
        }
        read()
    }

    private fun read() {
        val c = controller
        phonePlaying = c?.playbackState?.state == PlaybackState.STATE_PLAYING
        val meta = c?.metadata ?: return
        val newTitle = meta.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        val newArtist = (meta.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty()
        appName = label(c.packageName)
        if (newTitle.isNotBlank() && (newTitle != title || newArtist != artist)) {
            title = newTitle
            artist = newArtist
            val art = meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            phoneColor = art?.let { mainColor(it) }
            if (phonePlaying) songStarted(newTitle, newArtist)
        }
    }

    // A new song: remember it, and let Orbit know (title fades in, maybe a reaction)
    internal fun songStarted(title: String, artist: String) {
        if (settings.musicMemory) {
            val line = listOf(
                LocalDate.now().toString(), LocalTime.now().hour.toString(),
                if (settings.focusing()) "1" else "0", clean(title), clean(artist)
            ).joinToString("|")
            settings.musicLog = (settings.musicLog.lines().filter { it.isNotBlank() } + line).takeLast(300).joinToString("\n")
        }
        onSongChanged?.invoke(title, artist)
    }

    private fun clean(text: String) = text.replace("|", "/").replace("\n", " ").trim()

    private fun label(pkg: String): String = MUSIC_APPS.firstOrNull { it.third == pkg }?.second ?: try {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    // ---- Controls ----

    // Where commands go: Spotify on the computer if that's what's playing (or chosen), else the phone
    private fun onComputer() = spotify.connected &&
        (spotify.playing || (!phonePlaying && settings.musicWhere == "computer"))

    // "pause", "resume", "next", "previous", "louder", "quieter", "like"; returns what happened
    fun control(action: String): String {
        if (ownAudio() && action in listOf("pause", "resume", "next", "previous", "like")) {
            when (action) {
                "pause" -> orbit.pause()
                "resume" -> orbit.resume()
                "next" -> orbit.next()
                "previous" -> orbit.next(back = true)
                "like" -> return "Noted: they like ${orbit.title}"
            }
            return "Done: $action (${orbit.title})"
        }
        if (onComputer()) return spotify.control(action)
        val c = controller
        val t = c?.transportControls
        when (action) {
            "pause" -> if (t != null) t.pause() else key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            "resume" -> if (t != null) t.play() else key(KeyEvent.KEYCODE_MEDIA_PLAY)
            "next" -> if (t != null) t.skipToNext() else key(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> if (t != null) t.skipToPrevious() else key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "louder", "quieter" -> {
                val way = if (action == "louder") AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                repeat(2) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, way, 0) }
            }
            "like" -> return like()
            else -> return "Unknown action"
        }
        return "Done: $action"
    }

    // The same, from a tap or gesture (Spotify answers over the internet, so not on the screen's thread)
    fun controlSoon(action: String) {
        thread(name = "music-control") { control(action) }
    }

    // Pauses whatever's playing, right away (the quick "quiet!")
    fun pauseNow() {
        if (orbit.playing) orbit.pause()
        if (spotify.playing) thread(name = "music-pause") { spotify.control("pause") }
        if (phonePlaying) {
            val c = controller
            if (c != null) c.transportControls.pause() else key(KeyEvent.KEYCODE_MEDIA_PAUSE)
            phonePlaying = false
        }
        cancelSleepTimer()
