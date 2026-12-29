package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val MS = 1_000_000L

class CommitPacingTest {
    private val sent = ArrayList<Event>()
    private val client = Client(WaylandServer("/tmp/unused", NoopWindowHooks), -1, sent::add)
    private val surface = client.register(Surface(client, 20, 4))
    private val fifos = client.register(FifoManagerResource(client, 11, 1))
    private val timers = client.register(CommitTimingManagerResource(client, 12, 1))

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun fifo(id: Int = 30): FifoResource {
        fifos.request(1, argsOf(id, surface.id))
        return client.get<FifoResource>(id) ?: FifoResource(client, id, 1, surface)
    }

    private fun timer(id: Int = 31): CommitTimerResource {
        timers.request(1, argsOf(id, surface.id))
        return client.get<CommitTimerResource>(id) ?: CommitTimerResource(client, id, 1, surface)
    }

    private fun CommitTimerResource.at(nanos: Long) = request(0, argsOf((nanos / 1_000_000_000 ushr 32).toInt(), (nanos / 1_000_000_000).toInt(), (nanos % 1_000_000_000).toInt()))

    private fun commit(scale: Int) {
        surface.request(8, argsOf(scale))
        surface.request(6, argsOf())
    }

    private fun errors() = sent.map { ByteBuffer.wrap(it.bytes).order(ByteOrder.LITTLE_ENDIAN) }.filter { it.getInt(0) == 1 && it.getShort(4).toInt() == 0 }.map { it.getInt(8) to it.getInt(12) }

    @Test
    fun aCommitWaitsUntilTheOneBeforeWasShown() {
        val fifo = fifo()
        for (scale in 1..3) {
            fifo.request(0, argsOf())
            fifo.request(1, argsOf())
            commit(scale)
        }
        assertEquals(1, surface.bufferScale)
        surface.applyHeld(System.nanoTime())
        assertEquals(1, surface.bufferScale)
        surface.shownOnce()
        surface.applyHeld(System.nanoTime())
        assertEquals(2, surface.bufferScale)
        surface.shownOnce()
        surface.applyHeld(System.nanoTime())
        assertEquals(3, surface.bufferScale)
    }

    @Test
    fun anUnshownWindowGoesOnAfterAWhile() {
        val fifo = fifo()
        repeat(2) {
            fifo.request(0, argsOf())
            fifo.request(1, argsOf())
            commit(it + 1)
        }
        surface.applyHeld(System.nanoTime() + HIDDEN_FRAME_MS * MS)
        assertEquals(2, surface.bufferScale)
    }

    @Test
    fun aCommitWithoutConstraintsStaysBehindAHeldOne() {
        val target = System.nanoTime() + 10_000 * MS
        timer().at(target)
        commit(2)
        commit(3)
        assertEquals(1, surface.bufferScale)
        surface.applyHeld(target)
        assertEquals(3, surface.bufferScale)
    }

    @Test
    fun aCommitGoesOnWhenItsPictureReachesTheScreenAtTheAskedTime() {
        val gate = CommitGate()
        val constraints = CommitConstraints(target = 100 * MS)
        assertEquals(60 * MS, gate.waitFor(constraints, now = 10 * MS, lead = 30 * MS))
        assertEquals(0L, gate.waitFor(constraints, now = 70 * MS, lead = 30 * MS))
    }

    @Test
    fun aSynchronisedSubsurfaceDoesntWait() {
        val parent = client.register(Surface(client, 21, 4))
        client.register(Subsurface(client, 22, surface, parent))
        timer().at(System.nanoTime() + 10_000 * MS)
        commit(2)
        parent.request(6, argsOf())
        assertEquals(2, surface.bufferScale)
    }

    @Test
    fun heldCommitsOfADestroyedSurfaceAreAnswered() {
        timer().at(System.nanoTime() + 10_000 * MS)
        client.register(PresentationResource(client, 5, 2)).request(1, argsOf(surface.id, 100))
        surface.request(3, argsOf(101))
        commit(2)
        sent.clear()
        surface.request(0, argsOf())
        val gone = sent.map { ByteBuffer.wrap(it.bytes).order(ByteOrder.LITTLE_ENDIAN) }.filter { it.getInt(0) == 1 && it.getShort(4).toInt() == 1 }.map { it.getInt(8) }
        assertEquals(setOf(100, 101, surface.id), gone.toSet())
        assertNull(surface.applyHeld(Long.MAX_VALUE / 2))
    }

    private fun assertError(
        objectId: Int,
        code: Int,
        misuse: CommitPacingTest.() -> Unit,
    ) = assertEquals(listOf(objectId to code), CommitPacingTest().apply(misuse).errors())

    @Test
    fun wrongUseIsAnError() {
        assertError(fifos.id, 0) { repeat(2) { fifo(30 + it) } }
        assertError(timers.id, 0) { repeat(2) { timer(30 + it) } }
        assertError(31, 0) { timer().request(0, argsOf(0, 1, 1_000_000_000)) }
        assertError(31, 1) { timer().run { repeat(2) { at(1) } } }
        assertError(30, 0) { fifo().also { surface.request(0, argsOf()) }.request(0, argsOf()) }
        assertError(31, 2) { timer().also { surface.request(0, argsOf()) }.at(1) }
    }

    @Test
    fun swapchainsHaveAnImageForEveryRefreshAPictureIsInUse() {
        assertEquals(listOf(4, 6, 7, 8, 3), listOf(60_000, 90_000, 120_000, 240_000, 30_000).map(::imagesFor))
    }
}
