package com.haykg.nardi.dev

import android.content.Intent

/**
 * Debug-only dev launch hooks (the Android counterpart of the iOS `#if DEBUG`
 * launch arguments). Pass them as one string extra:
 *
 *   adb shell am start -n com.haykg.nardi/.MainActivity --es hooks "--dice 6 5 --flip"
 *
 * Hooks: `--dice D1 D2` rolls on the starting position; `--flip` draws from
 * black's side. Unknown or malformed hooks are ignored. This file is compiled
 * only into debug builds; `src/release` has a stub with no hook names.
 */
object DevHooks {
    const val EXTRA = "hooks"

    fun fromIntent(intent: Intent?): DevLaunch = parse(intent?.getStringExtra(EXTRA))

    fun parse(args: String?): DevLaunch {
        val tokens = args?.trim()?.split(Regex("\\s+"))?.filter { it.isNotEmpty() } ?: return DevLaunch()
        var launch = DevLaunch()
        var i = 0
        while (i < tokens.size) {
            when (tokens[i]) {
                "--dice" -> {
                    val d1 = tokens.getOrNull(i + 1)?.toIntOrNull()
                    val d2 = tokens.getOrNull(i + 2)?.toIntOrNull()
                    if (d1 in 1..6 && d2 in 1..6) launch = launch.copy(dice = d1!! to d2!!)
                    i += 2
                }
                "--flip" -> launch = launch.copy(flipped = true)
            }
            i++
        }
        return launch
    }
}
