package com.example.companion2

import androidx.core.net.toUri
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

// Where Spotify sends you back to Orbit after signing in (add exactly this in your Spotify app)
const val SPOTIFY_REDIRECT = "orbit://spotify"

// Spotify on your computer (or any Spotify device): Orbit sees what's playing and controls it
// through Spotify's own online service. Needs Spotify Premium (Spotify only allows remote control
// for Premium) and a free Spotify developer key that you make once (see the Music tab).
// Signing in uses the "PKCE" method, so there's no secret to keep: just the key's Client ID.
class SpotifyConnect(private val settings: Settings) {
    private val client = OkHttpClient.Builder().readTimeout(15, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()

    val connected get() = settings.spotifyRefresh.isNotBlank()
    @Volatile var status = ""
    @Volatile var playing = false
        private set
    @Volatile var title = ""
        private set
    @Volatile var artist = ""
        private set
    @Volatile var device = ""
        private set
    @Volatile var color: Int? = null
        private set
    @Volatile var onSong: ((String, String) -> Unit)? = null
    @Volatile private var watching = false
    @Volatile private var volumeBeforeDuck = -1
    @Volatile private var ducked = false

    // ---- Signing in ----

    // The web page where you sign in to Spotify and allow Orbit
    fun signInUrl(): String? {
        val id = settings.spotifyClientId.trim()
        if (id.isBlank()) return null
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        val random = SecureRandom()
        val verifier = (1..64).map { chars[random.nextInt(chars.length)] }.joinToString("")
        settings.spotifyVerifier = verifier
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
        )
        return "https://accounts.spotify.com/authorize".toUri().buildUpon()
            .appendQueryParameter("client_id", id)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", SPOTIFY_REDIRECT)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter(
                "scope", "user-read-playback-state user-modify-playback-state user-read-currently-playing"
            )
            .build().toString()
    }

    // Spotify sent you back to Orbit with a sign-in code: swap it for keys (on a background thread)
    fun finishSignIn(code: String) {
        status = "Connecting to Spotify…"
        thread(name = "spotify-sign-in") {
            try {
                val body = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("redirect_uri", SPOTIFY_REDIRECT)
                    .add("client_id", settings.spotifyClientId.trim())
                    .add("code_verifier", settings.spotifyVerifier)
                    .build()
                saveTokens(post("https://accounts.spotify.com/api/token", body))
                status = "✓ Connected to Spotify"
                startWatching()
            } catch (e: Exception) {
                Log.w("Orbit", "Spotify sign-in failed", e)
                status = "Couldn't connect: ${e.message}"
            }
        }
    }

    fun signOut() {
        settings.spotifyRefresh = ""
        settings.spotifyAccess = ""
        settings.spotifyExpires = ""
        playing = false
        status = "Not connected"
    }

    private fun saveTokens(answer: JSONObject) {
        settings.spotifyAccess = answer.getString("access_token")
        answer.optString("refresh_token").takeIf { it.isNotBlank() }?.let { settings.spotifyRefresh = it }
        settings.spotifyExpires = (System.currentTimeMillis() + answer.optLong("expires_in", 3600) * 1000 - 60_000).toString()
    }

    @Synchronized
    private fun token(): String {
        if (System.currentTimeMillis() < (settings.spotifyExpires.toLongOrNull() ?: 0L)) return settings.spotifyAccess
        val body = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", settings.spotifyRefresh)
            .add("client_id", settings.spotifyClientId.trim())
            .build()
        saveTokens(post("https://accounts.spotify.com/api/token", body))
        return settings.spotifyAccess
    }

    private fun post(url: String, body: FormBody): JSONObject =
        client.newCall(Request.Builder().url(url).post(body).build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("Spotify said ${response.code}")
            JSONObject(text)
        }

    // One call to Spotify's player service; returns the reply (or null if there's nothing to say)
    private fun api(method: String, path: String, body: JSONObject? = null): JSONObject? {
        val request = Request.Builder()
            .url("https://api.spotify.com/v1$path")
            .header("Authorization", "Bearer ${token()}")
            .method(method, if (method == "GET") null else (body?.toString() ?: "").toRequestBody(json))
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            when {
                response.code == 403 -> throw IllegalStateException("Spotify needs Premium for Orbit to control it")
                response.code == 404 -> throw IllegalStateException("Spotify isn't open on any device")
                !response.isSuccessful -> throw IllegalStateException("Spotify said ${response.code}")
            }
            return if (text.isBlank()) null else JSONObject(text)
