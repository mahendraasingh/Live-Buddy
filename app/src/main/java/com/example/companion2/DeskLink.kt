package com.example.companion2

import android.util.Log
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread
import org.json.JSONObject

// Where Orbit Desk (desk/orbit_desk.py, a small program on your computer) listens
const val DESK_PORT = 47800
const val DESK_DISCOVERY_PORT = 47801

// A problem already in plain words, shown to the person as it is
class DeskProblem(message: String) : Exception(message)

// Talks to Orbit Desk on your computer, so Orbit can look at your screen when you ask
// ("what do you think of this?") and hear news from coding agents. Everything stays on your home
// network.
//
// Pairing happens once, with the 6-digit code the computer shows: the phone and the computer
// swap keys and each proves it knows the code, which gives them a shared secret nobody else on
// the network can work out. After that the code is never sent: each request is signed with the
// secret, and the computer's answers (screen pictures, news) are encrypted with it.
//
// Plain sockets are used on purpose: it's a tiny local request, and Android blocks unencrypted
// HTTP libraries by default (which is right for the internet; here the content is encrypted by
// us instead, and it never leaves the house).
class DeskLink(private val settings: Settings) {
    // How the connection for agent news is doing (shown in settings; set by AgentBridge)
    @Volatile var agentState = "Off"

    private class Answer(val status: Int, val headers: Map<String, String>, val body: ByteArray)

    // Looks for computers running Orbit Desk on the network. Calls back (on a background
    // thread) with each one found: its name and address.
    fun find(done: (List<Pair<String, String>>) -> Unit) {
        thread(name = "desk-find") {
            val found = mutableListOf<Pair<String, String>>()
            try {
                DatagramSocket().use { socket ->
                    socket.broadcast = true
                    socket.soTimeout = 300
                    val ask = "ORBIT-DESK?".toByteArray()
                    socket.send(
                        DatagramPacket(ask, ask.size, InetAddress.getByName("255.255.255.255"), DESK_DISCOVERY_PORT)
                    )
                    val buffer = ByteArray(512)
                    val until = System.currentTimeMillis() + 2000
                    while (System.currentTimeMillis() < until) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(packet)
                        } catch (e: SocketTimeoutException) {
                            continue
                        }
                        // "ORBIT-DESK <port> <computer name>"
                        val parts = String(packet.data, 0, packet.length).trim().split(" ", limit = 3)
                        if (parts.size >= 2 && parts[0] == "ORBIT-DESK") {
                            val address = "${packet.address.hostAddress}:${parts[1]}"
                            if (found.none { it.second == address }) {
                                found.add(parts.getOrElse(2) { address } to address)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("Orbit", "Couldn't search for Orbit Desk", e)
            }
            done(found)
        }
    }

    // Pairs with the computer at the address, using the code it shows. Calls back (on a
    // background thread) with a message to show.
    fun pair(code: String, done: (String) -> Unit) {
        thread(name = "desk-pair") {
            val message = try {
                "✓ Paired with ${pairNow(code.trim())}"
            } catch (e: DeskProblem) {
                "✗ ${e.message}"
            } catch (e: Exception) {
                "✗ Couldn't reach it: ${e.message ?: e.javaClass.simpleName}. Is Orbit Desk running?"
            }
            done(message)
        }
    }

    private fun pairNow(code: String): String {
        if (!code.matches(Regex("\\d{6}"))) throw DeskProblem("type the 6-digit code Orbit Desk shows")
        // A random name for this phone, so the computer can tell paired phones apart
        val deviceId = settings.deskDeviceId.ifBlank {
            DeskCrypto.hex(DeskCrypto.random(16)).also { settings.deskDeviceId = it }
        }
        // 1) Swap public keys (a new key pair each time; only the shared secret is kept)
        val keys = DeskCrypto.newKeyPair()
        val phonePub = DeskCrypto.rawPublicKey(keys.public as ECPublicKey)
        val phoneNonce = DeskCrypto.random(16)
        val first = request(
            "POST", "/pair", JSONObject()
                .put("device_id", deviceId)
                .put("phone_pub", b64(phonePub))
                .put("phone_nonce", b64(phoneNonce))
                .toString().toByteArray()
        )
        when (first.status) {
            200 -> {}
            404 -> throw DeskProblem("Orbit Desk on the computer is an older version: update Orbit Desk on the computer")
            else -> throw DeskProblem(problem(first))
        }
        val answer = JSONObject(String(first.body))
        val deskPub = unb64(answer.getString("desk_pub"))
        val deskNonce = unb64(answer.getString("desk_nonce"))
        val transcript = DeskCrypto.transcript(deviceId.toByteArray(), phonePub, phoneNonce, deskPub, deskNonce)
        val shared = DeskCrypto.sharedSecret(keys, deskPub)
        val secret = DeskCrypto.hkdf(shared, DeskCrypto.sha256(transcript), "orbit-desk v3".toByteArray())

        // 2) Prove we know the code (tied to this swap, so it can't be reused). The computer only
        // proves it knows the code after we have, so nobody can ask it for something to guess
        // the code against.
        val codeKey = code.toByteArray()
        val second = request(
            "POST", "/pair/confirm", JSONObject()
                .put("device_id", deviceId)
                .put("phone_proof", b64(DeskCrypto.hmac(codeKey, "phone".toByteArray() + transcript)))
                .toString().toByteArray()
        )
        when (second.status) {
            200 -> {}
            401 -> throw DeskProblem("the pairing code is wrong")
            else -> throw DeskProblem(problem(second))
        }
        val confirmed = JSONObject(String(second.body))
        val deskProof = unb64(confirmed.optString("desk_proof"))
        // 3) Check the computer knows the code too: otherwise something else on the network
        // answered, pretending to be it
        if (!MessageDigest.isEqual(deskProof, DeskCrypto.hmac(codeKey, "desk".toByteArray() + transcript))) {
            throw DeskProblem(
                "the computer couldn't prove it knows the code, so it may not be your computer. " +
                    "Not paired; try again on your home network"
            )
        }
        settings.deskSecret = b64(secret)
        settings.deskName = confirmed.optString("name").ifBlank { settings.deskName }
        settings.deskCode = ""  // not needed any more (and older versions kept it here)
        return settings.deskName.ifBlank { "the computer" }
    }

    // Checks the connection to the paired computer. Calls back (on a background thread) with a
    // message to show.
    fun test(done: (String) -> Unit) {
        thread(name = "desk-test") {
            val message = try {
                val answer = signedGet("/check")
                when (answer.status) {
                    200 -> {
                        val info = JSONObject(String(answer.body))
                        settings.deskName = info.optString("name")
                        "✓ Connected to ${settings.deskName}" +
                            if (info.optBoolean("paused")) " (sharing is paused there)" else ""
                    }
                    else -> "✗ " + problem(answer)
                }
            } catch (e: DeskProblem) {
                "✗ ${e.message}"
            } catch (e: Exception) {
                "✗ Couldn't reach it: ${e.message ?: e.javaClass.simpleName}. Is Orbit Desk running?"
            }
            done(message)
        }
    }

    // A picture of the computer's screen (JPEG), or why not. Call from a background thread.
    fun screenshot(): Result<ByteArray> = try {
        val answer = signedGet("/screen")
        if (answer.status == 200) Result.success(answer.body) else Result.failure(Exception(problem(answer)))
    } catch (e: DeskProblem) {
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(Exception("couldn't reach the computer (is Orbit Desk running?)"))
    }

    // News from agents on the computer. Orbit Desk holds the request open (about 15 seconds)
    // until there's news, so it arrives the moment it's sent. Orbit says how it's doing in the
    // same request (is someone at the desk, is it asleep...), for agents that ask.
    // `quick`: answer straight away (when it first connects, to know it works)
    fun events(since: Long, boot: String, status: Map<String, String>, quick: Boolean = false): Result<AgentBatch> = try {
        val query = (mapOf("since" to since.toString(), "boot" to boot) + status +
            (if (quick) mapOf("wait" to "0") else emptyMap())).entries
            .joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val answer = signedGet("/events?$query", readTimeoutMs = 30_000)
        when (answer.status) {
            200 -> {
                val json = JSONObject(String(answer.body))
                val list = json.optJSONArray("events")
                val events = (0 until (list?.length() ?: 0)).mapNotNull { i ->
                    list?.optJSONObject(i)?.let {
                        AgentEvent(
                            it.optLong("id"), it.optString("kind"), it.optString("message").take(240),
                            it.optString("source").take(60), it.optString("move")
                        )
                    }
                }
                Result.success(AgentBatch(events, json.optLong("next", since), json.optString("boot")))
            }
            404 -> Result.failure(Exception("Orbit Desk on the computer is an older version: update it"))
            else -> Result.failure(Exception(problem(answer)))
