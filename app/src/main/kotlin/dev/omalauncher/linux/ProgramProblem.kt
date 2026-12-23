package dev.omalauncher.linux

sealed interface ProgramProblem {
    data class Stopped(
        val signal: String,
    ) : ProgramProblem

    data class NotStarted(
        val code: Int,
    ) : ProgramProblem

    data object WindowsCrash : ProgramProblem

    companion object {
        private const val SIGNAL_BASE = 128

        private val SIGNAL_CODES = SIGNAL_BASE + 1..SIGNAL_BASE + 64

        private val CRASHES =
            mapOf(4 to "SIGILL", 5 to "SIGTRAP", 6 to "SIGABRT", 7 to "SIGBUS", 8 to "SIGFPE", 9 to "SIGKILL", 11 to "SIGSEGV", 31 to "SIGSYS")

        fun ofExit(
            code: Int,
            windowSeen: Boolean,
        ): ProgramProblem? {
            CRASHES[code - SIGNAL_BASE]?.let { return Stopped(it) }
            return if (code == 0 || windowSeen || code in SIGNAL_CODES) null else NotStarted(code)
        }

        fun ofOutput(line: String): ProgramProblem? = if (line.startsWith("wine: Unhandled ")) WindowsCrash else null
    }
}
