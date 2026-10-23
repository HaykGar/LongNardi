package com.haykg.nardi.upload

import com.haykg.nardi.ui.KeyValueStore
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The Supabase project to upload to. Built only from real values, so a missing credential means no transport. */
class SupabaseConfig private constructor(val url: HttpUrl, val anonKey: String) {
    companion object {
        /** null unless [url] is an https URL with a host and [anonKey] is set (the build has no credentials). */
        fun of(url: String, anonKey: String): SupabaseConfig? {
            if (anonKey.isBlank() || !url.startsWith("https://")) return null
            if (PLACEHOLDER in url || PLACEHOLDER in anonKey) return null // the example file, not filled in
            val u = url.toHttpUrlOrNull() ?: return null
            if (u.host.isEmpty()) return null
            return SupabaseConfig(u, anonKey)
        }

        private const val PLACEHOLDER = "YOUR-"
    }
}

/**
 * The real uploader transport (iOS `SupabaseTransport`): Supabase anonymous auth
 * (the **Install ID**) plus a PostgREST insert into `games`, over OkHttp with no
 * SDK. The session (refresh token and user id) is kept in [store] (app-private),
 * so the Install ID survives relaunches; a reinstall may produce a new one.
 */
class SupabaseTransport(
    private val config: SupabaseConfig,
    private val store: KeyValueStore,
    private val client: OkHttpClient = defaultClient(),
    private val now: () -> Long = System::currentTimeMillis,
) : UploadTransport {
    @Serializable
    private data class Session(val accessToken: String, val refreshToken: String, val userId: String, val expiresAt: Long)

    @Serializable
    private data class Auth(val access_token: String, val refresh_token: String, val expires_in: Long, val user: User) {
        @Serializable
        data class User(val id: String)
    }

    /** HTTP failure worth retrying later (auth, timeout, rate limit, server error). */
    class HttpError(val status: Int) : IOException("HTTP $status")

    private val lock = Any()
    private var cached: Session? = store.getString(SESSION_KEY)?.let { runCatching { json.decodeFromString(Session.serializer(), it) }.getOrNull() }

    override suspend fun installId(): String = validSession().userId

    override suspend fun insert(row: String): InsertOutcome {
        val s = validSession()
        val (status, body) = post("rest/v1/games", s.accessToken, row, prefer = "return=minimal")
        return when {
            status in 200..299 -> InsertOutcome.INSERTED
            status == 409 || body.contains("23505") -> InsertOutcome.DUPLICATE
            else -> {
                if (status == 401) expireAccessToken() // refresh before the next attempt
                // Other 4xx (bad row, unknown column, RLS, too large) can never succeed: set the row aside.
                if (status in 400..499 && status !in listOf(401, 408, 429)) throw UploadRejected(status)
                throw HttpError(status)
            }
        }
    }

    // Auth

    private suspend fun validSession(): Session {
        val current = synchronized(lock) { cached }
        if (current != null && current.expiresAt > now() + 60_000) return current
        if (current != null) {
            try {
                return storeSession(post("auth/v1/token?grant_type=refresh_token", config.anonKey,
                    buildJsonObject { put("refresh_token", current.refreshToken) }.toString()))
            } catch (e: HttpError) {
                // Only a refresh token the server refuses (400/401) means a new identity; anything else propagates.
                if (e.status != 400 && e.status != 401) throw e
            }
        }
        return storeSession(post("auth/v1/signup", config.anonKey, "{}"))
    }

    private fun storeSession(response: Pair<Int, String>): Session {
        val (status, body) = response
        if (status !in 200..299) throw HttpError(status)
        val a = runCatching { json.decodeFromString(Auth.serializer(), body) }.getOrElse { throw IOException("malformed auth response") }
        val s = Session(a.access_token, a.refresh_token, a.user.id, now() + a.expires_in * 1000)
        save(s)
        return s
    }

    private fun expireAccessToken() {
        synchronized(lock) { cached?.let { save(it.copy(expiresAt = 0)) } }
    }

    private fun save(s: Session) = synchronized(lock) {
        cached = s
        store.putString(SESSION_KEY, json.encodeToString(Session.serializer(), s))
    }

    // HTTP

    private suspend fun post(path: String, bearer: String, body: String, prefer: String? = null): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val url = config.url.resolve(path) ?: throw IOException("bad path $path")
            val req = Request.Builder().url(url)
                .header("apikey", config.anonKey)
                .header("Authorization", "Bearer $bearer")
                .apply { if (prefer != null) header("Prefer", prefer) }
                .post(body.toRequestBody(JSON))
                .build()
            client.newCall(req).execute().use { it.code to (it.body?.string() ?: "") }
        }

    companion object {
        const val SESSION_KEY = "nardi.supabaseSession"
        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
