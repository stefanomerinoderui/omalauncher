package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredBatchTest {
    private val log = ArrayList<String>()
    private val failures = ArrayList<Throwable>()
    private val batch = DeferredBatch<String>(onFailure = { failures += it }, publish = { log += "publish $it" })

    private fun job(name: String) =
        batch.add {
            log += name
            batch.changed("toplevel")
        }

    @Test fun runsEveryJobThenPublishesOncePerItem() {
        job("parent")
        job("first child")
        job("second child")
        batch.run()
        assertEquals(listOf("parent", "first child", "second child", "publish toplevel"), log)
        assertTrue(batch.isEmpty)
    }

    @Test fun aFailingJobDoesNotSkipTheOthers() {
        batch.add { throw IllegalStateException("broken") }
        job("child")
        batch.run()
        assertEquals(listOf("child", "publish toplevel"), log)
        assertEquals(1, failures.size)
    }

    @Test fun aSecondRunStartsEmpty() {
        job("one")
        batch.run()
        log.clear()
        batch.run()
        assertEquals(emptyList<String>(), log)
    }
}
