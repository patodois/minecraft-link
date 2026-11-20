package dev.patodois.minecraftlink.client;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.patodois.minecraftlink.LinkSettings;
import dev.patodois.minecraftlink.Notices;
import dev.patodois.rewritelink.Control;
import dev.patodois.rewritelink.Control.Role;
import dev.patodois.rewritelink.Link;
import dev.patodois.rewritelink.LinkConfig;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * What a peer, or any local process that can open the port, can make the mod print: broken handshakes (no token needed) and a
 * guest that repeats {@code spawn} and focus requests. Every one of those is a line for the chat and the log; they must stay a
 * handful, whatever the peer sends, and carry no formatting codes or control characters from it.
 */
class NoticeFloodSessionTest {
    @BeforeAll
    static void version() {
        SharedConstants.tryDetectVersion();
    }

    private static void brokenHandshake(int port) throws Exception {
        try (Socket k = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
            k.setSoTimeout(2000);
            OutputStream out = k.getOutputStream();
            out.write("{\"type\":\"spawn\",\"entity\":1}\n".getBytes(StandardCharsets.UTF_8));
            out.flush();
            InputStream in = k.getInputStream();
            byte[] buf = new byte[512];
            try {
                while (in.read(buf) >= 0) {
                    // the host answers with a bye and closes
                }
            } catch (java.net.SocketTimeoutException ignored) {
                // left open: fine, the next one starts anyway
            }
        }
    }

    @Test
    void peerTriggeredNoticesAreLimitedAndCleaned() throws Exception {
        LinkSettings settings = new LinkSettings();
        settings.port = 0;
        Session s = Session.open(Role.HOST, settings, "tester");
        Link guest = null;
        try {
            for (int i = 0; i < 50; i++) brokenHandshake(s.controlPort);

            LinkConfig cfg = new LinkConfig("Test \u00a7cGuest\u0007");
            cfg.controlPort = s.controlPort;
            guest = Link.guest(cfg);
            long end = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < end && !(s.isConnected() && guest.isConnected())) {
                guest.poll();
                Thread.sleep(3);
            }
            assertTrue(s.isConnected(), "the host session connected to the guest");

            String provider = "\u00a7k\u00a7cevil\u001b[31m\u202e" + "p".repeat(200);
            for (int i = 0; i < 1000; i++) {
                guest.spawn(new Control.Spawn(1, provider, "asset", "name"));
                guest.setFocus(Role.GUEST);
                if (i % 20 == 0) guest.poll();
            }
            end = System.currentTimeMillis() + 2000;
            while (System.currentTimeMillis() < end) {
                guest.poll();
                Thread.sleep(5);
            }

            assertTrue(s.messages.size() <= Notices.MAX_QUEUED, "lines waiting for the chat: " + s.messages.size());
            List<String> lines = new ArrayList<>();
            for (String m; (m = s.messages.poll()) != null; ) lines.add(m);
            int spawned = 0, asks = 0, handshakes = 0;
            for (String m : lines) {
                if (m.startsWith("guest spawned entity")) spawned++;
                if (m.startsWith("the guest asks for the input focus")) asks++;
                if (m.startsWith("handshake failed")) handshakes++;
                assertTrue(m.length() <= Notices.LINE_MAX, "line too long: " + m.length());
                assertFalse(m.indexOf('\u00a7') >= 0, "a formatting code reached the chat: " + m);
                for (char c : m.toCharArray()) {
                    assertFalse(Character.isISOControl(c) || Character.getType(c) == Character.FORMAT, "control character in: " + m);
                }
            }
            assertTrue(spawned <= Notices.BURST, "spawn lines: " + spawned);
            assertTrue(asks <= Notices.BURST, "focus request lines: " + asks);
            assertTrue(handshakes <= Notices.BURST, "handshake lines: " + handshakes);
        } finally {
            if (guest != null) guest.close();
            s.closeBlocking();
        }
    }
}
