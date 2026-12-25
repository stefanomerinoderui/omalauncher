package dev.omalauncher.linux.portal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class FilePick(
    val request: PickRequest,
) {
    internal val paths = CompletableDeferred<List<String>>()

    fun choose(paths: List<String>) {
        this.paths.complete(paths)
    }

    fun cancel() = choose(emptyList())
}

class FilePicks(
    private val show: () -> Unit,
) {
    var current by mutableStateOf<FilePick?>(null)
        private set

    private val oneAtATime = Mutex()

    suspend fun pick(request: PickRequest): List<String> =
        oneAtATime.withLock {
            withContext(Dispatchers.Main) {
                val pick = FilePick(request)
                current = pick
                try {
                    show()
                    pick.paths.await()
                } finally {
                    current = null
                }
            }
        }
}
