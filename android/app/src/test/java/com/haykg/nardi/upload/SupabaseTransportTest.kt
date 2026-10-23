package com.haykg.nardi.upload

import com.haykg.nardi.ui.KeyValueStore
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The hand-rolled Supabase client (iOS `SupabaseTransport`): anonymous sign-in for
 * the **Install ID**, kept across launches, and the `games` insert with its status
 * mapping. Every request is answered by an in-process interceptor, so nothing
 * leaves the machine (the host below doesn't exist).
 */
class SupabaseTransportTest {
    private class MapStore : KeyValueStore {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    /** A fake server: records each request and answers with [answer] (or throws, for "offline"). */
    private class FakeServer(var answer: (Request) -> Pair<Int, String>) : Interceptor {
        val requests = mutableListOf<Request>()
        val bodies = mutableListOf<String>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            requests += req
            bodies += req.body?.let { b -> Buffer().also { b.writeTo(it) }.readUtf8() } ?: ""
            val (code, body) = answer(req)
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private val config = SupabaseConfig.of("https://example.invalid", "anon-key")!!
    private var now = 1_000_000L

    private fun auth(uid: String, access: String = "access-$uid", refresh: String = "refresh-$uid", expiresIn: Int = 3600) =
        200 to """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expiresIn,"user":{"id":"$uid"}}"""

    private fun transport(server: FakeServer, store: KeyValueStore) =
        SupabaseTransport(config, store, OkHttpClient.Builder().addInterceptor(server).build(), now = { now })

    private fun route(insert: Pair<Int, String> = 201 to "", vararg authAnswers: Pair<Int, String>): FakeServer {
        val queue = authAnswers.toMutableList()
        return FakeServer { req ->
            if (req.url.encodedPath.startsWith("/auth/")) queue.removeAt(0) else insert
        }
    }

    @Test
    fun configNeedsAnHttpsUrlAndAKey() {
        assertNotNull(SupabaseConfig.of("https://abc.supabase.co", "k"))
        assertNull(SupabaseConfig.of("", ""))
        assertNull(SupabaseConfig.of("https://abc.supabase.co", ""))
        assertNull(SupabaseConfig.of("http://abc.supabase.co", "k"))
        assertNull(SupabaseConfig.of("not a url", "k"))
        // The example file copied without filling it in.
        assertNull(SupabaseConfig.of("https://YOUR-PROJECT-REF.supabase.co", "YOUR-ANON-PUBLIC-KEY"))
    }

    @Test
    fun theInstallIdIsTheAnonymousUserAndSurvivesARelaunch() = runBlocking {
        val store = MapStore()
        val server = route(201 to "", auth("uid-1"))
        assertEquals("uid-1", transport(server, store).installId())
        val signup = server.requests.single()
        assertEquals("https://example.invalid/auth/v1/signup", signup.url.toString())
        assertEquals("POST", signup.method)
        assertEquals("anon-key", signup.header("apikey"))
        assertEquals("Bearer anon-key", signup.header("Authorization"))

        // Next launch: same identity, no new sign-up.
        assertEquals("uid-1", transport(server, store).installId())
        assertEquals(1, server.requests.size)
    }

    @Test
    fun anExpiredSessionIsRefreshedKeepingTheSameInstallId() = runBlocking {
        val store = MapStore()
        val server = route(201 to "", auth("uid-1", expiresIn = 3600), auth("uid-1", access = "fresh"))
        transport(server, store).installId()
        now += 3_600_000
        assertEquals("uid-1", transport(server, store).installId())
        val refresh = server.requests[1]
        assertEquals("/auth/v1/token", refresh.url.encodedPath)
        assertEquals("refresh_token", refresh.url.queryParameter("grant_type"))
        assertEquals("""{"refresh_token":"refresh-uid-1"}""", server.bodies[1])
    }

    @Test
    fun aRefreshTokenTheServerRefusesTakesANewIdentity() = runBlocking {
        val store = MapStore()
        val server = route(201 to "", auth("uid-1"), 400 to """{"error":"invalid_grant"}""", auth("uid-2"))
        transport(server, store).installId()
        now += 3_600_000
        assertEquals("uid-2", transport(server, store).installId())
    }

    @Test
    fun aRefreshThatFailsOfflineKeepsTheIdentityAndThrows() = runBlocking {
        val store = MapStore()
        val server = route(201 to "", auth("uid-1"))
        transport(server, store).installId()
        now += 3_600_000
        server.answer = { throw IOException("offline") }
        try {
            transport(server, store).installId()
            fail("expected a failure")
        } catch (_: IOException) {
        }
        server.answer = { req -> if (req.url.encodedPath == "/auth/v1/token") auth("uid-1") else 201 to "" }
        assertEquals("uid-1", transport(server, store).installId())
    }

    @Test
    fun aRowIsPostedToGamesWithTheUsersToken() = runBlocking {
        val server = route(201 to "", auth("uid-1"))
        val t = transport(server, MapStore())
        assertEquals(InsertOutcome.INSERTED, t.insert("""{"id":"x"}"""))
        val insert = server.requests.last()
        assertEquals("https://example.invalid/rest/v1/games", insert.url.toString())
        assertEquals("Bearer access-uid-1", insert.header("Authorization"))
        assertEquals("anon-key", insert.header("apikey"))
        assertEquals("return=minimal", insert.header("Prefer"))
        assertTrue(insert.body!!.contentType().toString().startsWith("application/json"))
        assertEquals("""{"id":"x"}""", server.bodies.last())
    }

    @Test
    fun anAlreadyStoredIdCountsAsADuplicate() = runBlocking {
        assertEquals(InsertOutcome.DUPLICATE, transport(route(409 to "", auth("u")), MapStore()).insert("{}"))
        assertEquals(InsertOutcome.DUPLICATE,
            transport(route(400 to """{"code":"23505"}""", auth("u")), MapStore()).insert("{}"))
    }

    @Test
    fun aRowTheServerRefusesForGoodIsRejected() = runBlocking {
        for (status in listOf(400, 403, 404, 413, 422)) {
            try {
                transport(route(status to """{"code":"PGRST204"}""", auth("u")), MapStore()).insert("{}")
                fail("$status should be a rejection")
            } catch (e: UploadRejected) {
                assertEquals(status, e.status)
            }
        }
    }

    @Test
    fun authTimeoutRateLimitAndServerErrorsAreRetriedLater() = runBlocking {
        for (status in listOf(401, 408, 429, 500, 503)) {
            try {
                transport(route(status to "", auth("u")), MapStore()).insert("{}")
                fail("$status should fail")
            } catch (e: UploadRejected) {
                fail("$status must not be a rejection")
            } catch (_: Exception) {
            }
        }
    }

    @Test
    fun anUnauthorisedInsertRefreshesTheSessionNextTime() = runBlocking {
        val store = MapStore()
        var insertStatus = 401
        val auths = mutableListOf(auth("uid-1"), auth("uid-1", access = "fresh"))
        val server = FakeServer { req -> if (req.url.encodedPath.startsWith("/auth/")) auths.removeAt(0) else insertStatus to "" }
        val t = transport(server, store)
        runCatching { t.insert("{}") }
        insertStatus = 201
        assertEquals(InsertOutcome.INSERTED, t.insert("{}"))
        assertEquals("/auth/v1/token", server.requests[2].url.encodedPath)
        assertEquals("Bearer fresh", server.requests.last().header("Authorization"))
    }
}
