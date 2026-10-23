package com.haykg.nardi.dev

import android.content.Intent

/** Release stub: dev launch hooks are compiled out (see src/debug/.../DevHooks.kt). */
object DevHooks {
    @Suppress("UNUSED_PARAMETER")
    fun fromIntent(intent: Intent?): DevLaunch = DevLaunch()
}
