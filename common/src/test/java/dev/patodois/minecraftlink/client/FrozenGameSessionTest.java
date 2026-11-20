package dev.patodois.minecraftlink.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.patodois.minecraftlink.LinkSettings;
import dev.patodois.rewritelink.Control.Role;
import dev.patodois.rewritelink.Link;
import dev.patodois.rewritelink.LinkConfig;
import dev.patodois.rewritelink.LinkEvent;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * CONTRACT 7: heartbeats come from the game's loop, so "a frozen game stops beating and its peer notices". A session that follows the
 * game's ticks polls the link (which is what sends the heartbeats) only while the game has ticked lately.
 */
class FrozenGameSessionTest {
    @BeforeAll
    static void version() {
        SharedConstants.tryDetectVersion();
    }

    @Test
    void aFrozenGameStopsBeatingAndItsPeerLosesIt() throws Exception {
        LinkSettings settings = new LinkSettings();
        settings.port = 0;
        settings.heartbeatMs = 100;
        Session s = Session.open(Role.HOST, settings, "tester");
        s.followGameTicks();
        Link guest = null;
        try {
            LinkConfig cfg = new LinkConfig("Test Guest");
            cfg.controlPort = s.controlPort;
            cfg.heartbeatMs = 100;
            cfg.timeoutMs = 500;
            guest = Link.guest(cfg);
            boolean lost = false;
            // the game ticks every 50 ms for 2 s: the session stays up
            long end = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < end) {
                s.gameTick();
                for (LinkEvent e : guest.poll()) if (e instanceof LinkEvent.Lost) lost = true;
                Thread.sleep(50);
            }
            assertTrue(s.isConnected() && guest.isConnected(), "connected while the game ticks");
            assertFalse(lost, "not lost while the game ticks");

            // the game freezes: no tick any more. The guest must find the host lost.
            end = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < end && !lost) {
                for (LinkEvent e : guest.poll()) if (e instanceof LinkEvent.Lost) lost = true;
                Thread.sleep(10);
            }
            assertTrue(lost, "the guest lost the frozen host");

            // the game wakes up: the session finds out too (the guest may connect again right after, which is fine)
            boolean hostLost = false;
            end = System.currentTimeMillis() + 3000;
            while (System.currentTimeMillis() < end && !hostLost) {
                s.gameTick();
                guest.poll();
                for (String m; (m = s.messages.poll()) != null; ) if (m.startsWith("link lost")) hostLost = true;
                Thread.sleep(50);
            }
            assertTrue(hostLost, "the host saw the session end once it ran again");
        } finally {
            if (guest != null) guest.close();
            s.closeBlocking();
        }
    }
}
