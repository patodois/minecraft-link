package dev.patodois.minecraftlink.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.patodois.minecraftlink.LinkSettings;
import dev.patodois.rewritelink.Control.Role;
import dev.patodois.rewritelink.Endpoint;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code /link stop} followed at once by {@code /link host} (CONTRACT 6.1, 6.2): the old host's close (bye, half-close, drain, then
 * removing the endpoint file) runs on a helper thread. A new host started before it ends finds its port still bound, or has its endpoint
 * file removed by the old close. {@link LinkManager} therefore starts the new host only when {@link SessionCloser#busy()} is false.
 */
class RestartSessionTest {
    @BeforeAll
    static void version() {
        SharedConstants.tryDetectVersion();
    }

    private static LinkSettings settings(Path file, int port) {
        LinkSettings s = new LinkSettings();
        s.port = port;
        s.tokenAuth = true;
        s.endpointFile = file.toString();
        return s;
    }

    private static boolean waitFor(java.util.function.BooleanSupplier c, long ms) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (c.getAsBoolean()) return true;
            Thread.sleep(2);
        }
        return c.getAsBoolean();
    }

    @Test
    void aNewHostOnTheSamePortStartsAfterTheOldCloseAndKeepsItsEndpointFile(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("mc.json");
        Session a = Session.open(Role.HOST, settings(file, 0), "host");
        int port = a.controlPort;
        Session guest = Session.open(Role.GUEST, settings(file, 1), "guest");
        Session b = null;
        SessionCloser closer = new SessionCloser();
        try {
            assertTrue(waitFor(() -> a.isConnected() && guest.isConnected(), 6000), "connected");
            Thread t = closer.close(a, false);
            assertTrue(closer.busy(), "the close runs on its helper thread");
            // what LinkManager does with a /link host that comes now: wait for the close, never start beside it
            assertTrue(waitFor(() -> !closer.busy(), 5000), "the close ends");
            assertFalse(t.isAlive());
            Thread.sleep(200);
            java.util.List<String> said = new java.util.ArrayList<>();
            for (String m; (m = guest.messages.poll()) != null; ) said.add(m);
            assertTrue(said.contains("link lost: peer said bye: closing"), "the old host said bye (CONTRACT 6.1): " + said);
            b = Session.open(Role.HOST, settings(file, port), "host"); // the same port: no BindException
            assertEquals(port, b.controlPort);
            Thread.sleep(300); // anything the old close still had to do would have done it by now
            assertTrue(Files.isRegularFile(file), "the new host's endpoint file is still there");
            assertEquals(port, Endpoint.read(file).controlPort());
            Session nb = b;
            assertTrue(waitFor(() -> nb.isConnected() && guest.isConnected(), 6000), "the guest reconnects to the new host");
            // the collision send gate keys on this: the first peer of the new session is not the first peer of the old one
            assertTrue(a.peerNumber > 0 && b.peerNumber > 0 && a.peerNumber != b.peerNumber, a.peerNumber + " " + b.peerNumber);
        } finally {
            guest.closeBlocking();
            if (b != null) b.closeBlocking();
            a.closeBlocking();
        }
    }

    @Test
    void waitingCloseJoinsForAtMostTheGivenTime() throws Exception {
        LinkSettings s = new LinkSettings();
        s.port = 0;
        Session a = Session.open(Role.HOST, s, "host");
        SessionCloser closer = new SessionCloser();
        Thread t = closer.close(a, true);
        assertFalse(t.isAlive(), "game exit waits for the bye");
        assertFalse(closer.busy());
    }
}
