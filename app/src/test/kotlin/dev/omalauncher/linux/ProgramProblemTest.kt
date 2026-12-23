package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProgramProblemTest {
    @Test fun aCrashSignalIsReportedEvenAfterTheWindowOpened() {
        assertEquals(ProgramProblem.Stopped("SIGSEGV"), ProgramProblem.ofExit(139, windowSeen = true))
        assertEquals(ProgramProblem.Stopped("SIGABRT"), ProgramProblem.ofExit(134, windowSeen = false))
    }

    @Test fun beingClosedIsNotAProblem() {
        assertNull(ProgramProblem.ofExit(0, windowSeen = false))
        assertNull(ProgramProblem.ofExit(143, windowSeen = false))
        assertNull(ProgramProblem.ofExit(1, windowSeen = true))
    }

    @Test fun anErrorBeforeAnyWindowMeansItDidNotStart() {
        assertEquals(ProgramProblem.NotStarted(127), ProgramProblem.ofExit(127, windowSeen = false))
    }

    @Test fun wineSaysWhenAWindowsProgramCrashes() {
        assertEquals(ProgramProblem.WindowsCrash, ProgramProblem.ofOutput("wine: Unhandled page fault on read access to 0000000000000000 at address 0000000140001000 (thread 0024), starting debugger..."))
        assertNull(ProgramProblem.ofOutput("wine: created the configuration directory '/root/.wine'"))
    }
}
