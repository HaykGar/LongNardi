package com.haykg.nardi.dev

import org.junit.Assert.assertEquals
import org.junit.Test

class DevHooksTest {
    @Test
    fun noArgsIsANormalLaunch() {
        assertEquals(DevLaunch(), DevHooks.parse(null))
        assertEquals(DevLaunch(), DevHooks.parse(""))
    }

    @Test
    fun diceAndFlipAreRead() {
        assertEquals(DevLaunch(dice = 6 to 5, flipped = true), DevHooks.parse("--dice 6 5 --flip"))
    }

    @Test
    fun malformedOrUnknownArgsAreIgnored() {
        assertEquals(DevLaunch(), DevHooks.parse("--dice 9 x --bogus"))
    }
}
