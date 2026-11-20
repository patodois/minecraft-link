package dev.patodois.minecraftlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class NoticesTest {
    private static List<String> drain(Notices n) {
        List<String> out = new ArrayList<>();
        for (String m; (m = n.poll()) != null; ) out.add(m);
        return out;
    }

    @Test
    void aBurstPassesThenTheRestIsCountedAndReportedOnce() {
        AtomicLong now = new AtomicLong(1_000);
        Notices n = new Notices(now::get);
        for (int i = 0; i < 1000; i++) n.add("spawn", "guest spawned entity " + i);
        List<String> first = drain(n);
        assertEquals(Notices.BURST, first.size(), first.toString());
        assertEquals(1000 - Notices.BURST, n.suppressed());
        n.flush();
        assertTrue(drain(n).isEmpty(), "no room yet for the summary");
        now.addAndGet(Notices.REFILL_MS);
        n.flush();
        List<String> later = drain(n);
        assertEquals(List.of((1000 - Notices.BURST) + " more \"spawn\" notices were not shown (too many; /link status counts them)"), later);
        // another kind was never held back
        n.add("focus", "input focus is now with the guest");
        assertEquals(List.of("input focus is now with the guest"), drain(n));
    }

    @Test
    void theQueueIsBoundedWhenNobodyDrainsIt() {
        Notices n = new Notices(() -> 0);
        for (int i = 0; i < 1000; i++) n.add("kind " + i, "line " + i);
        assertEquals(Notices.MAX_QUEUED, n.size());
        assertEquals(1000 - Notices.MAX_QUEUED, n.suppressed());
    }

    @Test
    void peerTextLosesFormattingCodesAndControlCharactersAndIsCut() {
        assertEquals("redbold[31mrtl", Notices.peerText("\u00a7cred\u00a7lbold\u001b[31m\u202ertl\u0000\n"));
        String longText = "x".repeat(1000);
        String cut = Notices.peerText(longText);
        assertEquals(Notices.PEER_TEXT_MAX, cut.length());
        assertTrue(cut.endsWith("..."));
        assertEquals("null", Notices.peerText(null));
        // never half of a surrogate pair
        String emoji = "a" + "\ud83d\ude00".repeat(100);
        String c = Notices.clean(emoji, 10);
        assertTrue(c.endsWith("..."), c);
        String body = c.substring(0, c.length() - 3);
        assertTrue(!Character.isHighSurrogate(body.charAt(body.length() - 1)), c);
        Notices n = new Notices(() -> 0);
        n.add("k", "\u00a7k" + "y".repeat(5000));
        String line = n.poll();
        assertEquals(Notices.LINE_MAX, line.length());
        assertNull(n.poll());
    }
}
