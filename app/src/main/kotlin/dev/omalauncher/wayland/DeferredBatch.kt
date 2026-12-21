package dev.omalauncher.wayland

internal class DeferredBatch<T>(
    private val onFailure: (Throwable) -> Unit,
    private val publish: (T) -> Unit,
) {
    private var jobs = ArrayList<Deferred>(4)
    private var running = ArrayList<Deferred>(4)
    private val changed = LinkedHashSet<T>()

    val isEmpty get() = jobs.isEmpty()

    fun add(job: Deferred) {
        jobs += job
    }

    fun changed(item: T) {
        changed += item
    }

    fun run() {
        running = jobs.also { jobs = running }
        for (job in running) {
            try {
                job.run()
            } catch (e: Exception) {
                onFailure(e)
            } catch (e: OutOfMemoryError) {
                onFailure(e)
            }
        }
        running.clear()
        changed.forEach(publish)
        changed.clear()
    }
}
