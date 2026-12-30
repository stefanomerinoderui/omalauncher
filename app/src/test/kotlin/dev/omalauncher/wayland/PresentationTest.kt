package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val MS = 1_000_000L
private const val SHOWN = 1
private const val DISCARDED = 2

class PresentationTest {
    private val sent = ArrayList<Event>()
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks)
    private val client = Client(server, -1, sent::add)
    private val queue = FeedbackQueue()
    private val swapchain = WsiSwapchain(ptr = 1L, width = 1280, height = 720, mailbox = false)
    private val content = WsiContent()

    private fun frame(index: Int) = WsiFrame(swapchain, index, fence = -1).also { it.inPlane = true }

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun words(event: Event) = ByteBuffer.wrap(event.bytes, 0, event.size).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().let { b -> IntArray(b.remaining(), b::get) }

    private fun answers() = sent.map(::words).filter { it[0] >= 100 }.map { it[0] to (it[1] and 0xffff) }

    private fun commit(
        id: Int?,
        now: Long,
    ) = queue.committed(listOfNotNull(id).map { Feedback(client, it) }, content.newest, now)

    private fun arrive(
        frame: WsiFrame,
        now: Long,
    ) {
        content.add(frame)
        queue.frameArrived(frame, now)
    }

    private fun shown(now: Long): List<Int> {
        sent.clear()
        queue.takeShown(content, now).forEach { it.presented(now, 8 * MS, 1, 1) }
        return answers().filter { it.second == SHOWN }.map { it.first }
    }

    @Test
    fun theClockIsAnnounced() {
        client.register(PresentationResource(client, 5, 2))
        assertEquals(listOf(5, 1), words(sent.single()).let { listOf(it[0], it[2]) })
    }

    @Test
    fun aPresentedEventCarriesTheTimeAndEndsTheObject() {
        client.register(OutputResource(client, 7, 4))
        sent.clear()
        Feedback(client, 100).presented(at = 5_000_000_123L, period = 8_333_333, vsync = (1L shl 32) + 2, flags = 7)
        val (output, presented, gone) = sent.map(::words)
        assertEquals(listOf(100, 0, 7), listOf(output[0], output[1] and 0xffff, output[2]))
        assertEquals(listOf(0, 5, 123, 8_333_333, 1, 2, 7), presented.drop(2))
        assertEquals(listOf(1, 1, 100), listOf(gone[0], gone[1] and 0xffff, gone[2]))
    }

    @Test
    fun aSurfaceNoWindowShowsAnswersDiscarded() {
        val surface = client.register(Surface(client, 20, 4))
        client.register(PresentationResource(client, 5, 2)).request(1, argsOf(surface.id, 100))
        sent.clear()
        surface.request(6, argsOf())
        assertEquals(listOf(100 to DISCARDED), answers())
    }

    @Test
    fun aDestroyedSurfaceAnswersDiscarded() {
        val surface = client.register(Surface(client, 20, 4))
        client.register(PresentationResource(client, 5, 2)).request(1, argsOf(surface.id, 100))
        surface.request(0, argsOf())
        assertEquals(listOf(100 to DISCARDED), answers())
    }

    @Test
    fun aCachedCommitReplacedByNewContentIsDiscarded() {
        val parent = client.register(Surface(client, 21, 4))
        val surface = client.register(Surface(client, 20, 4))
        client.register(Subsurface(client, 22, surface, parent))
        val presentation = client.register(PresentationResource(client, 5, 2))
        presentation.request(1, argsOf(surface.id, 100))
        surface.request(6, argsOf())
        sent.clear()
        surface.request(1, argsOf(0, 0, 0))
        presentation.request(1, argsOf(surface.id, 101))
        surface.request(6, argsOf())
        assertEquals(listOf(100 to DISCARDED), answers())
    }

    @Test
    fun aQueuedFrameIsAnsweredWhenItIsShown() {
        arrive(frame(0), 0)
        commit(100, 0)
        arrive(frame(1), 0)
        commit(101, 0)
        assertEquals(emptyList<Int>(), shown(MS))
        content.advance()
        assertEquals(listOf(100), shown(8 * MS))
        assertFalse(queue.isEmpty)
        content.advance()
        assertEquals(listOf(101), shown(16 * MS))
        assertTrue(queue.isEmpty)
    }

    @Test
    fun aCommitReadBeforeItsFrameWaitsForThatFrame() {
        arrive(frame(0), 0)
        commit(100, 0)
        content.advance()
        shown(0)
        commit(101, 8 * MS)
        assertEquals(emptyList<Int>(), shown(9 * MS))
        arrive(frame(1), 9 * MS)
        assertEquals(emptyList<Int>(), shown(16 * MS))
        content.advance()
        assertEquals(listOf(101), shown(17 * MS))
    }

    @Test
    fun aCommitWithoutAFrameIsAnsweredAndDoesntShiftTheNextOnes() {
        arrive(frame(0), 0)
        commit(100, 0)
        content.advance()
        shown(0)
        commit(101, 2 * MS)
        assertEquals(listOf(101), shown(8 * MS))
        arrive(frame(1), 10 * MS)
        commit(102, 10 * MS)
        content.advance()
        assertEquals(listOf(102), shown(16 * MS))
    }

    @Test
    fun aFrameThatWasNeverShownIsDiscarded() {
        val skipped = frame(0)
        arrive(skipped, 0)
        commit(100, 0)
        content.advance()
        skipped.drop()
        sent.clear()
        queue.takeShown(content, MS)
        assertEquals(listOf(100 to DISCARDED), answers())
    }

    @Test
    fun aCommitReadAfterItsFrameWasReplacedGetsThatFramesTime() {
        val first = frame(0)
        arrive(first, 0)
        content.advance()
        first.presentation = MeasuredPresentation(8 * MS, posted = 0, server.presentationTimes::answer).also { it.shown(at = 50 * MS, measured = true) }
        commit(100, MS)
        arrive(frame(1), 2 * MS)
        commit(101, 2 * MS)
        content.advance()
        sent.clear()
        val current = queue.takeShown(content, 8 * MS)
        assertEquals(listOf(100 to SHOWN), answers())
        assertEquals((50 * MS).toInt(), sent.map(::words).first { it[0] == 100 }[4])
        assertEquals(1, current.size)
    }

    @Test
    fun aMeasuredTimeAnswersEarlierAndLaterQuestionsAboutTheSamePicture() {
        val shown = MeasuredPresentation(8 * MS, posted = 0, server.presentationTimes::answer)
        shown.add(listOf(Feedback(client, 100)))
        assertEquals(emptyList<Pair<Int, Int>>(), answers())
        shown.shown(at = 50 * MS, measured = true)
        shown.add(listOf(Feedback(client, 101)))
        assertEquals(listOf(100 to SHOWN, 101 to SHOWN), answers())
        val times = sent.map(::words).filter { it[0] >= 100 }.map { it[4] to it[8] }
        assertEquals(List(2) { (50 * MS).toInt() to 7 }, times)
    }

    @Test
    fun aPictureReplacedBeforeTheScreenTookItIsDiscarded() {
        val replaced = MeasuredPresentation(8 * MS, posted = 0, server.presentationTimes::answer)
        replaced.add(listOf(Feedback(client, 100)))
        replaced.notShown()
        replaced.add(listOf(Feedback(client, 101)))
        assertEquals(listOf(100 to DISCARDED, 101 to DISCARDED), answers())
    }

    @Test
    fun aPictureIsExpectedAtTheFirstRefreshWhoseDeadlineItMet() {
        fun expected(posted: Long) = presentationAfter(posted, deadline = 100, present = 120, period = 10)
        assertEquals(listOf(110L, 120L, 120L, 130L, 130L), listOf(90L, 91L, 100L, 101L, 110L).map(::expected))
    }

    @Test
    fun refreshesAreCountedAcrossJitterAndRateChanges() {
        val counter = VsyncCounter()
        val first = counter.at(1000 * MS, 10 * MS)
        assertEquals(first, counter.at(1001 * MS, 10 * MS))
        assertEquals(first + 1, counter.at(1009 * MS, 10 * MS))
        assertEquals(first + 3, counter.at(1030 * MS, 10 * MS))
        assertEquals(first + 5, counter.at(1070 * MS, 20 * MS))
        assertEquals(first + 5, counter.at(1050 * MS, 20 * MS))
    }
}
