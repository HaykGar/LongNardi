package com.haykg.nardi.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * JNI smoke test on a device/emulator, against the NDK-built libnardi in the APK.
 * Same shared fixture and assertions as the JVM test (NardiEngineJvmTest); the
 * fixture is packaged as a test asset from shared/fixtures.
 */
@RunWith(AndroidJUnit4::class)
class NardiEngineDeviceTest {
    @Test
    fun startPositionMatchesSharedFixture() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().context
        val text = ctx.assets.open("start_position.json").bufferedReader().use { it.readText() }
        NardiEngine().use { assertEngineMatches(it, StartPositionFixture.parse(text)) }
    }
}
