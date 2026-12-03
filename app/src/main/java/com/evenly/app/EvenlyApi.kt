package com.evenly.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.KeyStore
import java.time.Instant
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

/** Shared production API. All network methods must be called off Android's main thread. */
class EvenlyApi(context: Context) {
    class ApiException(message: String, val status: Int, val code: String = "") : IOException(message)

    private data class Session(
        val access: String,
        val refresh: String,
        val expiresAt: Long,
        val userId: String,
        val email: String,
        val displayName: String
    )

    private val sessionStorage = SessionStorage(context.applicationContext)
    @Volatile private var current: Session? = sessionStorage.load()?.let { saved ->
        runCatching {
            Session(saved.getString("access"), saved.getString("refresh"),
                saved.getLong("expires"), saved.getString("user"), saved.optString("email"),
                saved.optString("displayName"))
        }.getOrNull()
    }
    private val origin by lazy {
        try {
            val u = URL(BuildConfig.SUPABASE_URL)
            require(u.protocol == "https" && u.host.isNotBlank() &&
                u.userInfo == null && u.query == null && u.ref == null &&
                (u.path.isEmpty() || u.path == "/"))
            BuildConfig.SUPABASE_URL.trimEnd('/')
        } catch (_: Exception) {
            throw ApiException("This build has not been configured for Evenly.", 0)
        }
    }
    private val apiKey by lazy {
        val value = BuildConfig.SUPABASE_KEY
        val legacyAnon = runCatching {
            val bytes = Base64.decode(value.split('.')[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            JSONObject(String(bytes, Charsets.UTF_8)).optString("role") == "anon"
        }.getOrDefault(false)
        if (!value.startsWith("sb_publishable_") && !legacyAnon)
            throw ApiException("This build is missing its public Evenly key.", 0)
        value
    }

    fun hasSession(): Boolean = current != null
    fun currentUserId(): String? = current?.userId
    fun currentEmail(): String? = current?.email
    fun currentDisplayName(): String? = current?.displayName

    @Synchronized
    fun signIn(email: String, password: String) {
        val json = request("auth/v1/token?grant_type=password",
            JSONObject().put("email", email.trim()).put("password", password)) as? JSONObject
            ?: throw ApiException("We couldn't sign you in. Please try again.", 0)
        updateSession(parseSession(json))
    }

    @Synchronized
    fun signOut() {
        val previous = current
        updateSession(null)
        if (previous != null) {
            // Local sign-out is already complete even if an offline server call fails.
            try { request("auth/v1/logout?scope=local", null, previous.access) } catch (_: IOException) {}
        }
    }

    fun rpc(name: String, args: JSONObject = JSONObject()): Any? {
        require(name.matches(Regex("[a-z_]{1,40}"))) { "Invalid Evenly operation." }
        val session = ensureSession()
        return try {
            request("rest/v1/rpc/evenly_$name", args, session.access)
        } catch (e: ApiException) {
            if (e.status != 401) throw e
            // A 401 rejected auth before executing a function; refresh once, not on uncertain timeouts.
            val renewed = ensureSession(session.access)
            if (renewed.userId != session.userId)
                throw ApiException("Sign in to the original account to continue.", 401)
            request("rest/v1/rpc/evenly_$name", args, renewed.access)
        }
    }

    fun listGroups(): JSONArray = rpc("list_groups") as? JSONArray
        ?: throw ApiException("Evenly returned an unexpected group list.", 0)

    fun group(id: String): JSONObject = rpc("group", JSONObject().put("group_id", id)) as? JSONObject
        ?: throw ApiException("This group is no longer available.", 404)

    fun createGroup(name: String, kind: String, currency: String, displayName: String): String =
        rpc("create_group", JSONObject().put("group_name", name).put("group_kind", kind)
            .put("group_currency", currency).put("display_name", displayName)) as? String
            ?: throw ApiException("Evenly didn't return a group ID.", 0)

    fun join(invite: String, displayName: String): String =
        rpc("join", JSONObject().put("invite_code", invite).put("display_name", displayName)) as? String
            ?: throw ApiException("Evenly didn't return a group ID.", 0)

    fun saveExpense(
        groupId: String, title: String, note: String, category: String, amount: Long,
        payer: String, shares: JSONObject, onDate: String, requestId: String = UUID.randomUUID().toString()
    ): String {
        val owner = currentUserId() ?: throw ApiException("Sign in to continue.", 401)
        return rpc("save_offline", JSONObject().put("group_id", groupId).put("entry_kind", "expense")
            .put("entry_title", title).put("entry_note", note).put("entry_category", category)
            .put("entry_amount", amount).put("entry_payer", payer).put("entry_shares", shares)
            .put("entry_recipient", JSONObject.NULL).put("on_date", onDate).put("client_id", requestId)
            .put("queue_owner", owner)) as? String
            ?: throw ApiException("Evenly didn't return an expense ID.", 0)
    }

    fun chatMessages(groupId: String, beforeTime: String? = null, beforeId: String? = null): JSONArray =
        rpc("chat_list", JSONObject().put("group_id", groupId)
            .put("before_time", beforeTime ?: JSONObject.NULL).put("before_id", beforeId ?: JSONObject.NULL)) as? JSONArray
            ?: throw ApiException("Evenly returned an unexpected chat response.", 0)

    fun chatStatus(groupId: String): JSONObject =
        rpc("chat_state", JSONObject().put("group_id", groupId)) as? JSONObject
            ?: throw ApiException("Evenly returned an unexpected chat state.", 0)

    fun chatSend(groupId: String, messageId: String, body: String, attachmentId: String? = null): String =
        rpc("chat_send", JSONObject().put("group_id", groupId).put("message_id", messageId)
            .put("message_body", body).put("file_id", attachmentId ?: JSONObject.NULL)
            .put("expense_id", JSONObject.NULL)) as? String
            ?: throw ApiException("Evenly didn’t confirm the message.", 0)

    fun chatRead(groupId: String, id: String) {
        rpc("chat_mark_read", JSONObject().put("group_id", groupId).put("message_id", id))
    }

    fun chatTyping(groupId: String, typing: Boolean) {
        rpc("chat_typing", JSONObject().put("group_id", groupId).put("typing", typing))
    }

    fun chatDelete(groupId: String, id: String, everyone: Boolean) {
        rpc("chat_delete", JSONObject().put("group_id", groupId).put("message_id", id).put("for_everyone", everyone))
    }

    fun chatClear(groupId: String) {
        rpc("chat_clear", JSONObject().put("group_id", groupId))
    }

    fun chatAttachmentUpload(groupId: String, id: String, name: String, mime: String, bytes: ByteArray) {
        require(bytes.size in 1..CHAT_FILE_LIMIT && mime in CHAT_FILE_TYPES) { "Choose a supported file up to 2 MB." }
        val path = rpc("chat_reserve", JSONObject().put("group_id", groupId).put("file_id", id)
            .put("file_name", name).put("media_type", mime)) as? String
            ?: throw ApiException("Evenly didn’t reserve this attachment.", 0)
        if (!path.startsWith("$groupId/$id.")) throw ApiException("Invalid attachment path.", 0)
        chatStorage(groupId, path, mime, bytes)
    }

    fun chatAttachmentDownload(groupId: String, path: String, mime: String): ByteArray {
        require(mime in CHAT_FILE_TYPES) { "Unsupported attachment." }
        return chatStorage(groupId, path, mime, null) ?: throw ApiException("Couldn’t open the attachment.", 0)
    }

    private fun chatStorage(groupId: String, path: String, mime: String, payload: ByteArray?): ByteArray? {
        if (!path.startsWith("$groupId/") ||
            !path.matches(Regex("[0-9a-fA-F-]{36}/[0-9a-fA-F-]{36}\\.(jpg|jpeg|png|webp|pdf|txt|csv)")))
            throw ApiException("Invalid attachment path.", 0)
        val bearer = ensureSession().access
        val pathPrefix = if (payload == null) "authenticated/" else ""
        val c = (URL("$origin/storage/v1/object/${pathPrefix}evenly-chat/$path").openConnection() as HttpsURLConnection).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 12_000
            readTimeout = 17_000
            requestMethod = if (payload != null) "POST" else "GET"
            setRequestProperty("apikey", apiKey)
            setRequestProperty("Authorization", "Bearer $bearer")
            setRequestProperty("Cache-Control", "no-store")
        }
        return try {
            if (payload != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", mime)
                c.setRequestProperty("x-upsert", "false")
                c.setFixedLengthStreamingMode(payload.size)
                c.outputStream.use { it.write(payload) }
            }
            val http = c.responseCode
            // A previous upload under this immutable ID may have succeeded before the socket broke.
            if (payload != null && http == 409) return null
            if (http !in 200..299) throw ApiException("This attachment is unavailable.", http)
            if (payload != null) null else {
                if (c.contentLengthLong > CHAT_FILE_LIMIT) throw ApiException("This attachment is too large.", http)
                c.inputStream.use { stream ->
                    val buffer = ByteArray(8192)
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        if (out.size() + count > CHAT_FILE_LIMIT) throw ApiException("This attachment is too large.", http)
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
            }
        } catch (e: ApiException) {
            throw e
        } catch (_: IOException) {
            throw ApiException("Couldn’t transfer the attachment. Check your connection and retry.", 0)
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val CHAT_FILE_LIMIT = 2 * 1024 * 1024
        val CHAT_FILE_TYPES = setOf("image/jpeg", "image/png", "image/webp", "application/pdf", "text/plain", "text/csv")
    }

    @Synchronized
    private fun ensureSession(rejected: String? = null): Session {
        val old = current ?: throw ApiException("Sign in to continue.", 401)
        if (old.expiresAt > Instant.now().epochSecond + 30 && old.access != rejected) return old
        try {
            val json = request("auth/v1/token?grant_type=refresh_token",
                JSONObject().put("refresh_token", old.refresh)) as? JSONObject
                ?: throw ApiException("Couldn't refresh your session. Try again.", 0)
            return parseSession(json, old).also { updateSession(it) }
        } catch (e: ApiException) {
            if (e.status in listOf(400, 401, 403)) {
                updateSession(null)
                throw ApiException("Your session expired. Sign in again.", 401)
            }
            throw e
        }
    }

    private fun parseSession(json: JSONObject, previous: Session? = null): Session {
        val user = json.optJSONObject("user")
        val email = user?.optString("email")?.takeIf { it.isNotBlank() } ?: previous?.email.orEmpty()
        val display = user?.optJSONObject("user_metadata")?.optString("display_name")
            ?.takeIf { it.isNotBlank() } ?: previous?.displayName
            ?: email.substringBefore('@').ifEmpty { "Member" }
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token")
        val userId = user?.optString("id")?.takeIf { it.isNotBlank() } ?: previous?.userId.orEmpty()
        if (access.isBlank() || refresh.isBlank() || userId.isBlank() ||
            previous != null && previous.userId != userId)
            throw ApiException("Evenly returned an invalid session.", 0)
        return Session(access, refresh, json.optLong("expires_at").takeIf { it > 0 }
            ?: (Instant.now().epochSecond + json.optLong("expires_in", 3600)), userId, email, display)
    }

    private fun updateSession(value: Session?) {
        current = value
        if (value == null) sessionStorage.clear() else sessionStorage.save(JSONObject()
            .put("access", value.access).put("refresh", value.refresh).put("expires", value.expiresAt)
            .put("user", value.userId).put("email", value.email).put("displayName", value.displayName))
    }

    private fun request(path: String, body: JSONObject?, bearer: String? = null): Any? {
        val publicKey = apiKey
        val connection = (URL("$origin/$path").openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 12_000
            readTimeout = 17_000
            setRequestProperty("apikey", publicKey)
            if (bearer != null) setRequestProperty("Authorization", "Bearer $bearer")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Cache-Control", "no-store")
        }
        return try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val text = (if (status in 200..299) connection.inputStream else connection.errorStream)?.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var count: Int
                while (stream.read(buffer).also { count = it } != -1) {
                    if (output.size() + count > 8 * 1024 * 1024)
                        throw ApiException("This response was too large. Please try again.", status)
                    output.write(buffer, 0, count)
                }
                output.toString("UTF-8")
            }.orEmpty()
            if (status !in 200..299) {
                val details = runCatching { JSONObject(text) }.getOrNull()
                val code = details?.optString("code")?.takeIf { it.isNotBlank() }
                    ?: details?.optString("error_code").orEmpty()
                val explanation = when {
                    path.contains("grant_type=password") && status in 400..403 -> when (code) {
                        "email_not_confirmed" -> "Confirm your email on the Evenly website, then sign in."
                        else -> "Sign-in failed. Check your email and password."
                    }
                    status == 429 -> "Too many requests. Wait a moment and try again."
                    code in listOf("P0001", "42501", "22023") ->
                        details?.optString("message")?.take(180)?.ifEmpty { null } ?: "This action isn’t available."
                    else -> "Evenly couldn’t complete this request. Please try again."
                }
                throw ApiException(explanation, status, code)
            }
            if (text.isBlank()) null else try {
                JSONTokener(text).nextValue().let { if (it === JSONObject.NULL) null else it }
            } catch (_: Exception) {
                throw ApiException("Evenly returned an unexpected response.", status)
            }
        } catch (e: ApiException) {
            throw e
        } catch (_: IOException) {
            throw ApiException("Can’t reach Evenly. Check your internet connection and try again.", 0)
        } finally {
            connection.disconnect()
        }
    }

    /** Preferences contain only ciphertext; keys are generated inside Android Keystore. */
    private class SessionStorage(context: Context) {
        private val preferences = context.getSharedPreferences("evenly_auth_v1", Context.MODE_PRIVATE)
        private val alias = "evenly_auth_v1"
        private fun key(create: Boolean): SecretKey? {
            val vault = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (vault.getKey(alias, null) as? SecretKey)?.let { return it }
            if (!create) return null
            return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        }
        fun load(): JSONObject? {
            val value = preferences.getString("session", null) ?: return null
            return try {
                val split = value.split(':', limit = 2)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key(false) ?: error("Missing key"),
                    GCMParameterSpec(128, Base64.decode(split.first(), Base64.NO_WRAP)))
                JSONObject(String(cipher.doFinal(Base64.decode(split.last(), Base64.NO_WRAP)), Charsets.UTF_8))
            } catch (_: Exception) { clear(); null }
        }
        fun save(value: JSONObject) {
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key(true) ?: error("Missing key"))
                val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
                val ciphertext = Base64.encodeToString(
                    cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
                if (!preferences.edit().putString("session", "$iv:$ciphertext").commit()) clear()
            } catch (_: Exception) {
                // Keep the current session in memory if this device's Keystore is unavailable.
                clear()
            }
        }
        fun clear() { preferences.edit().remove("session").commit() }
    }
}
