package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class RumbleTest {
    private fun parse(vararg fields: Int): Rumble {
        val record = ByteBuffer.allocate(Rumble.SIZE).order(ByteOrder.LITTLE_ENDIAN)
        fields.forEach { record.putShort(it.toShort()) }
        return Rumble.parse(record.array())
    }

    @Test fun strengthBecomesAnAndroidAmplitude() = assertEquals(Rumble(255, 128, 300, 2), parse(0xffff, 0x8000, 300, 2))

    @Test fun aFaintRumbleIsStillFelt() = assertEquals(1, parse(1, 0, 300, 0).strong)

    @Test fun aGameThatNeverStopsItDoesNotShakeForever() = assertEquals(Rumble.LONGEST_MS, parse(0xffff, 0, 0xffff, 0).millis)

    @Test
    fun noStrengthOrNoLengthIsSilence() {
        assertTrue(parse(0, 0, 300, 0).silent)
        assertTrue(parse(0xffff, 0xffff, 0, 0).silent)
        assertFalse(parse(0, 1, 1, 0).silent)
    }
}
