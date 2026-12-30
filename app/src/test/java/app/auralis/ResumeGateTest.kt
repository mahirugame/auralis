package app.auralis

import org.junit.Assert.assertEquals
import org.junit.Test

class ResumeGateTest {
    @Test fun newerRequestWins() {
        val g = ResumeGate(); g.onDisconnect(true); val a = g.arm(); g.onUserRequest(); assertEquals(false, g.consume(a))
    }
    @Test fun repeatedReconnectResumesOnlyOnce() {
        val g = ResumeGate(); g.onDisconnect(true); val a = g.arm(); g.onDisconnect(false); val b = g.arm()
        assertEquals(false, g.consume(a)); assertEquals(true, g.consume(b)); assertEquals(false, g.consume(b))
    }
    @Test fun pausedBeforeUnplugStaysPaused() { val g = ResumeGate(); g.onDisconnect(false); assertEquals(false, g.consume(g.arm())) }
}
