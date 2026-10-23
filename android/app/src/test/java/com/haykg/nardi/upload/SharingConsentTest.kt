package com.haykg.nardi.upload

import com.haykg.nardi.history.SavedGame
import com.haykg.nardi.ui.KeyValueStore
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one-time sharing notice and the "Share anonymous game data" setting (iOS
 * `SharingConsentTests`). Nothing uploads until the notice has been acknowledged
 * once; after that the setting decides, at the time a game finishes.
 */
class SharingConsentTest {
    private class MapStore : KeyValueStore {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String): String? = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    private val dir: File = Files.createTempDirectory("consent").toFile()

    @After
    fun tearDown() { dir.deleteRecursively() }

    @Test
    fun aFreshInstallHasNotConsentedAndOwesTheNotice() {
        val consent = SharingConsent(MapStore())
        assertTrue(consent.noticePending.value)
        assertFalse(consent.uploadAllowed)
        assertTrue(consent.sharing.value) // the setting defaults on, as on iOS
    }

    @Test
    fun acknowledgingTheNoticeOnceAllowsUploadsAndSurvivesARestart() {
        val store = MapStore()
        SharingConsent(store).acknowledgeNotice()
        val next = SharingConsent(store)
        assertFalse(next.noticePending.value)
        assertTrue(next.uploadAllowed)
    }

    @Test
    fun turningSharingOffInSettingsStopsUploadsAndIsKept() {
        val store = MapStore()
        SharingConsent(store).apply { acknowledgeNotice(); setSharing(false) }
        val next = SharingConsent(store)
        assertFalse(next.sharing.value)
        assertFalse(next.uploadAllowed)
    }

    @Test
    fun theStoredKeysAreTheIosOnes() {
        val store = MapStore()
        SharingConsent(store).apply { acknowledgeNotice(); setSharing(false) }
        assertEquals(mapOf("nardi.shareBannerDismissed" to "true", "nardi.shareGameData" to "false"), store.map)
    }

    @Test
    fun aGameFinishedBeforeTheNoticeOrWhileOptedOutNeverUploads() = runBlocking {
        val store = MapStore()
        val consent = SharingConsent(store)
        val t = FakeTransport()
        fun uploader() = GameUploader(dir, t, appVersion = "1", build = "1", sendPlatform = true, sharingEnabled = { consent.uploadAllowed })
        fun game(id: String) = SavedGame(id = id, dateMillis = 0, opponent = "EASY", humanIsWhite = true, firstSide = 0,
            winnerWhite = true, mars = false, turnCount = 0, turns = "[]")

        uploader().submit(game("before-notice"))
        consent.acknowledgeNotice()
        consent.setSharing(false)
        uploader().submit(game("opted-out"))
        consent.setSharing(true)
        uploader().apply { retryPending(); awaitIdle() }
        assertTrue(t.sent.isEmpty())

        uploader().submit(game("shared"))
        assertEquals(1, t.sent.size)
    }
}
