package com.haykg.nardi.upload

import com.haykg.nardi.ui.KeyValueStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The player's choice about sharing anonymous game data, and the one-time notice
 * that asks for it (iOS `SharingConsent`, same stored keys). Local history never
 * consults this: it only gates cloud uploads.
 *
 * Unlike iOS (where the notice is always shown before the first game), uploads
 * here are allowed only once the notice has been acknowledged, so no game can
 * upload before the player has been asked.
 */
class SharingConsent(private val store: KeyValueStore) {
    private val _sharing = MutableStateFlow(store.getString(SHARING_KEY) != "false")
    /** "Share anonymous game data" (default on), the Settings toggle. */
    val sharing: StateFlow<Boolean> = _sharing.asStateFlow()

    private val _noticePending = MutableStateFlow(store.getString(NOTICE_KEY) != "true")
    /** The notice shows on launch until it is acknowledged once. */
    val noticePending: StateFlow<Boolean> = _noticePending.asStateFlow()

    /** A finished game may be queued for upload now. */
    val uploadAllowed: Boolean get() = !_noticePending.value && _sharing.value

    fun acknowledgeNotice() {
        store.putString(NOTICE_KEY, "true")
        _noticePending.value = false
    }

    fun setSharing(on: Boolean) {
        store.putString(SHARING_KEY, on.toString())
        _sharing.value = on
    }

    /** Dev hook: bring the notice back. */
    fun resetNotice() {
        store.putString(NOTICE_KEY, "false")
        _noticePending.value = true
    }

    companion object {
        const val SHARING_KEY = "nardi.shareGameData"
        /** Keeps the iOS key's old "Banner" name. */
        const val NOTICE_KEY = "nardi.shareBannerDismissed"

        const val NOTICE_COPY = "Your finished games are shared anonymously to help improve Nardi. " +
            "If you'd rather not share them, you can turn this off anytime in Settings."
    }
}
