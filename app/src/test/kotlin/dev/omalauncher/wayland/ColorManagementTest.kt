package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val SRGB = 9
private const val PQ = 11
private const val BT709 = 1
private const val BT2020 = 6
private const val PERCEPTUAL = 0

private const val CREATE = 0
private const val SET_TRANSFER = 1
private const val SET_PRIMARIES = 3
private const val SET_LUMINANCES = 5
private const val SET_MASTERING_LUMINANCE = 7
private const val SET_MAX_CONTENT = 8
private const val SET_MAX_AVERAGE = 9

private class ColorClient(
    peakNits: Int? = 1000,
) {
    val sent = ArrayList<Event>()
    val server = WaylandServer("/tmp/unused", NoopWindowHooks, hdrPeakNits = { peakNits })
    val client = Client(server, -1, sent::add)
    val surface = client.register(Surface(client, 20, 4))
    val manager = client.register(ColorManagerResource(client, 11, 1))

    fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    fun commit() = surface.request(6, argsOf())

    fun managed(): ColorSurfaceResource {
        manager.request(2, argsOf(12, surface.id))
        return client.get<ColorSurfaceResource>(12)!!
    }

    fun creator(vararg settings: List<Int>): ImageDescriptionCreator {
        manager.request(5, argsOf(13))
        val creator = client.get<ImageDescriptionCreator>(13)!!
        settings.forEach { creator.request(it[0], argsOf(*it.drop(1).toIntArray())) }
        return creator
    }

    fun described(
        transfer: Int,
        primaries: Int,
    ): ImageDescriptionResource {
        creator(listOf(SET_TRANSFER, transfer), listOf(SET_PRIMARIES, primaries)).request(CREATE, argsOf(14))
        return client.get<ImageDescriptionResource>(14)!!
    }

    fun failed() = sent.any { it.bytes.let { bytes -> word(bytes, 0) == 1 && word(bytes, 1) and 0xffff == 0 } }

    fun eventsOf(id: Int) = sent.map { it.bytes }.filter { word(it, 0) == id }.map { word(it, 1) and 0xffff to it }
}

private fun word(
    bytes: ByteArray,
    index: Int,
) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(index * 4)

class ColorManagementTest {
    @Test
    fun anHdrDescriptionCountsFromTheNextCommitUntilItIsUnset() =
        with(ColorClient()) {
            val managed = managed()
            managed.request(1, argsOf(described(PQ, BT2020).id, PERCEPTUAL))
            assertNull(surface.hdrNits)
            commit()
            assertEquals(0, surface.hdrNits)
            managed.request(2, argsOf())
            commit()
            assertNull(surface.hdrNits)
            assertFalse(failed())
        }

    @Test
    fun destroyingTheObjectEndsHdrToo() =
        with(ColorClient()) {
            val managed = managed()
            managed.request(1, argsOf(described(PQ, BT2020).id, PERCEPTUAL))
            commit()
            managed.request(0, argsOf())
            commit()
            assertNull(surface.hdrNits)
        }

    @Test
    fun ordinaryPicturesStayOrdinary() =
        with(ColorClient()) {
            managed().request(1, argsOf(described(SRGB, BT709).id, PERCEPTUAL))
            commit()
            assertNull(surface.hdrNits)
            assertFalse(failed())
        }

    @Test
    fun aCombinationAndroidCannotShowFailsAndCannotBeUsed() =
        with(ColorClient()) {
            val description = described(PQ, BT709)
            assertEquals(listOf(0), eventsOf(description.id).map { it.first })
            managed().request(1, argsOf(description.id, PERCEPTUAL))
            assertTrue(failed())
        }

    @Test
    fun theScreenTellsItsBrightness() =
        with(ColorClient(peakNits = 1000)) {
            manager.request(1, argsOf(15, 0))
            client.get<ColorOutputResource>(15)!!.request(1, argsOf(16))
            client.get<ImageDescriptionResource>(16)!!.request(1, argsOf(17))
            val told = eventsOf(17)
            assertEquals(listOf(2, 3, 5, 6, 7, 8, 0), told.map { it.first })
            assertEquals(BT2020, word(told.first { it.first == 3 }.second, 2))
            assertEquals(PQ, word(told.first { it.first == 5 }.second, 2))
            assertEquals(1000, word(told.first { it.first == 8 }.second, 3))
            assertNull(client.get<ImageInformationResource>(17))
        }

    @Test
    fun aDescriptionTheProgramMadeTellsNothing() =
        with(ColorClient()) {
            described(PQ, BT2020).request(1, argsOf(17))
            assertTrue(failed())
        }

    @Test
    fun hdrIsPreferredOnlyForFramesShownDirectly() =
        with(ColorClient()) {
            manager.request(3, argsOf(18, surface.id))
            val feedback = client.get<ColorFeedbackResource>(18)!!
            feedback.request(1, argsOf(19))
            assertFalse(client.get<ImageDescriptionResource>(19)!!.description!!.hdr)
            surface.attachExternalWsi()
            feedback.preferredMayHaveChanged()
            assertEquals(1, eventsOf(18).size)
            feedback.preferredMayHaveChanged()
            assertEquals(1, eventsOf(18).size)
            feedback.request(1, argsOf(21))
            assertTrue(client.get<ImageDescriptionResource>(21)!!.description!!.hdr)
        }

    @Test
    fun misuseIsAnError() {
        val transfer = listOf(SET_TRANSFER, PQ)
        val primaries = listOf(SET_PRIMARIES, BT2020)
        val misuses =
            listOf<ColorClient.() -> Unit>(
                { creator(transfer).request(CREATE, argsOf(14)) },
                { creator(transfer, transfer) },
                { creator(listOf(SET_TRANSFER, 5)) },
                { creator(listOf(SET_PRIMARIES, 7)) },
                { creator(listOf(SET_LUMINANCES, 0, 80, 80)) },
                { creator(listOf(SET_MASTERING_LUMINANCE, 10_000, 1)) },
                { creator(transfer, primaries, listOf(SET_MAX_CONTENT, 100), listOf(SET_MAX_AVERAGE, 200)).request(CREATE, argsOf(14)) },
                { manager.request(4, argsOf(14)) },
                { manager.request(6, argsOf(14)) },
                { managed().request(1, argsOf(99, PERCEPTUAL)) },
                { managed().request(1, argsOf(described(PQ, BT2020).id, 1)) },
                {
                    managed()
                    manager.request(2, argsOf(30, surface.id))
                },
            )
        misuses.forEachIndexed { i, misuse -> assertTrue("misuse $i", ColorClient().apply(misuse).failed()) }
    }

    @Test
    fun anUnknownAverageBrightnessIsAccepted() =
        with(ColorClient()) {
            creator(
                listOf(SET_TRANSFER, PQ),
                listOf(SET_PRIMARIES, BT2020),
                listOf(SET_MASTERING_LUMINANCE, 0, 1000),
                listOf(SET_MAX_CONTENT, 1000),
                listOf(SET_MAX_AVERAGE, 0),
            ).request(CREATE, argsOf(14))
            assertFalse(failed())
        }

    @Test
    fun aFullDescriptionIsAccepted() =
        with(ColorClient()) {
            val creator =
                creator(
                    listOf(SET_TRANSFER, PQ),
                    listOf(SET_PRIMARIES, BT2020),
                    listOf(6, 708_000, 292_000, 170_000, 797_000, 131_000, 46_000, 312_700, 329_000),
                    listOf(SET_MASTERING_LUMINANCE, 100, 1000),
                    listOf(SET_MAX_CONTENT, 800),
                    listOf(SET_MAX_AVERAGE, 300),
                )
            creator.request(CREATE, argsOf(14))
            managed().request(1, argsOf(14, PERCEPTUAL))
            commit()
            assertEquals(800, surface.hdrNits)
            assertFalse(failed())
        }
}
