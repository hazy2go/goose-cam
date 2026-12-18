package com.hazy.puppycam.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import com.hazy.puppycam.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.webrtc.PeerConnection
import java.io.IOException
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class ApiError(val code: Int, message: String) : IOException(message)

/** Who this device is signed in as. The token is encrypted with a key that never leaves the device's keystore. */
class Account(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("account", Context.MODE_PRIVATE)
    val http: OkHttpClient = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()

    var server: String
        get() = prefs.getString("server", null) ?: BuildConfig.SERVER
        set(v) = prefs.edit { putString("server", v.trim().trimEnd('/')) }
    var name: String
        get() = prefs.getString("name", "") ?: ""
        set(v) = prefs.edit { putString("name", v) }
    /** "camera", "viewer" or empty before the first choice. */
    var role: String
        get() = prefs.getString("role", "") ?: ""
        set(v) = prefs.edit { putString("role", v) }

    @Volatile var token: String? = prefs.getString("token", null)?.let { runCatching { open(it) }.getOrNull() }
        private set

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("account", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("account", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }
    private fun seal(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }
    private fun open(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
        return String(c.doFinal(b, 12, b.size - 12))
    }
    private fun store(t: String?) {
        token = t
        prefs.edit { if (t == null) remove("token") else putString("token", seal(t)) }
    }

    suspend fun login(password: String, who: String, newRole: String) {
        val r = call("POST", "/api/login", obj("password" to password, "name" to who, "kind" to "android", "role" to newRole), signedIn = false)
        name = who; role = newRole
        store(r.str("token") ?: throw IOException("The server sent no token."))
    }
    suspend fun logout() {
        runCatching { call("POST", "/api/logout", obj()) }
        forget()
    }
    fun forget() = store(null)

    suspend fun call(method: String, path: String, body: JsonObject? = null, signedIn: Boolean = true, client: OkHttpClient? = null): JsonObject = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(server + path)
            .method(method, body?.toString()?.toRequestBody("application/json".toMediaType()) ?: if (method == "POST") "{}".toRequestBody() else null)
        if (signedIn) req.header("Authorization", "Bearer ${token ?: throw ApiError(401, "Please sign in.")}")
        (client ?: http).newCall(req.build()).execute().use { res ->
            val text = res.body.string()
            val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (!res.isSuccessful) throw ApiError(res.code, o?.str("error") ?: "The server answered ${res.code}.")
            o ?: JsonObject(emptyMap())
        }
    }

    suspend fun events(): List<Event> = json.decodeFromJsonElement(call("GET", "/api/events")["events"] ?: JsonArray(emptyList()))

    suspend fun iceServers(): List<PeerConnection.IceServer> = runCatching {
        call("GET", "/api/ice")["iceServers"]!!.jsonArray.map { it.jsonObject }.map { s ->
            val urls = when (val u = s["urls"]) { is JsonArray -> u.map { (it as JsonPrimitive).content }; is JsonPrimitive -> listOfNotNull(u.contentOrNull); else -> emptyList() }
            PeerConnection.IceServer.builder(urls).apply { s.str("username")?.let(::setUsername); s.str("credential")?.let(::setPassword) }.createIceServer()
        }
    }.getOrElse { listOf(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()) }
}
