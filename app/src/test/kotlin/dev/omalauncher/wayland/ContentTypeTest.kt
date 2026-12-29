package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val SECOND = 1_000_000_000L

class ContentTypeTest {
    private val sent = ArrayList<Event>()
    private val client = Client(WaylandServer("/tmp/unused", NoopWindowHooks), -1, sent::add)
    private val surface = client.register(Surface(client, 20, 4))
    private val manager = client.register(ContentTypeManagerResource(client, 11, 1))

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun Surface.commit() = request(6, argsOf())

    private fun contentType(id: Int): SurfaceContentTypeResource {
        manager.request(1, argsOf(id, surface.id))
        return client.get<SurfaceContentTypeResource>(id)!!
    }

    private fun VideoRate.play(
        fps: Double,
        from: Long,
        seconds: Int,
        jitter: Long = 0,
    ): Long {
        val pictures = (fps * seconds).toInt()
        repeat(pictures) { picture(from + (it * SECOND / fps).toLong() + if (it % 2 == 0) jitter else 0) }
        return from + (pictures * SECOND / fps).toLong()
    }

    @Test
    fun theTypeCountsFromTheNextCommitUntilTheObjectIsGone() {
        val type = contentType(12)
        type.request(1, argsOf(CONTENT_VIDEO))
        assertEquals(CONTENT_NONE, surface.contentType)
        surface.commit()
        assertEquals(CONTENT_VIDEO, surface.contentType)
        type.request(0, argsOf())
        assertEquals(CONTENT_VIDEO, surface.contentType)
        surface.commit()
        assertEquals(CONTENT_NONE, surface.contentType)
    }

    @Test
    fun aSecondTypeForASurfaceIsAnErrorUnlessTheFirstIsGone() {
        contentType(12).request(0, argsOf())
        contentType(13)
        sent.clear()
        manager.request(1, argsOf(14, surface.id))
        assertNull(client.get<SurfaceContentTypeResource>(14))
        val error = ByteBuffer.wrap(sent.first().bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(1, manager.id, 0), listOf(error.getInt(0), error.getInt(8), error.getInt(12)))
    }

    @Test
    fun aVideoIsRecognisedDespiteUnevenPictures() {
        val expected = listOf(23.976 to 24, 24.0 to 24, 25.0 to 25, 29.97 to 30, 50.0 to 50, 59.94 to 60)
        for ((fps, rate) in expected) assertEquals(rate, VideoRate().apply { play(fps, SECOND, 4, jitter = 8_000_000) }.rate)
    }

    @Test
    fun otherSpeedsAreNotTakenForAVideo() {
        for (fps in listOf(10.0, 27.0, 40.0, 72.0, 120.0)) assertEquals(0, VideoRate().apply { play(fps, SECOND, 4) }.rate)
    }

    @Test
    fun theRateSurvivesAPauseAndAShortChangeOfSpeed() {
        val video = VideoRate()
        var now = video.play(24.0, SECOND, 4)
        now = video.play(120.0, now, 1)
        assertEquals(24, video.rate)
        now = video.play(24.0, now + 60 * SECOND, 1)
        assertEquals(24, video.rate)
        video.play(60.0, now, 5)
        assertEquals(60, video.rate)
    }

    @Test
    fun onlyAVideoThatFillsTheWindowSetsItsRate() {
        contentType(12).request(1, argsOf(CONTENT_VIDEO))
        surface.commit()
        surface.videoRate.play(24.0, SECOND, 4)

        fun rateAt(
            width: Int,
            height: Int,
        ) = windowVideoRate(listOf(Layer(surface = surface, store = null, x = 0, y = 0, width = width, height = height, scale = 1f, inPopup = false)), 1000, 2000)
        assertEquals(24, rateAt(1000, 560))
        assertEquals(24, rateAt(997, 560))
        assertEquals(0, rateAt(500, 280))
    }
}
