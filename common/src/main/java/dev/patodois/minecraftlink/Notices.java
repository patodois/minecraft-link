package dev.patodois.minecraftlink;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.LongSupplier;

/**
 * The lines the link puts in the player's chat and the log. Most of them are caused by the peer, or by any local process that
 * connects to the port (a broken handshake needs no token), so they are limited here before they reach the game thread:
 *
 * <ul>
 *   <li>per kind of notice, a burst of {@link #BURST} lines, then one line every {@link #REFILL_MS} ms; the lines held back are
 *       counted and reported as one "N more ... not shown" line when the kind may speak again;</li>
 *   <li>at most {@link #MAX_QUEUED} lines wait for the game thread, whatever the kinds;</li>
 *   <li>every line is cleaned: control characters, Unicode format characters and Minecraft's {@code §} formatting codes are
 *       removed and it is cut to {@link #LINE_MAX} characters; text that came from the peer is cut to {@link #PEER_TEXT_MAX} with
 *       {@link #peerText} before it is put into a line.</li>
 * </ul>
 *
 * <p>The link thread adds, the game thread polls. Knows nothing about Minecraft; plain Java 8.
 */
public final class Notices {
    /** Lines of one kind that may follow each other at once. */
    public static final int BURST = 3;
    /** After a burst, one more line of that kind per this many milliseconds. */
    public static final long REFILL_MS = 5000;
    /** The most lines waiting for the game thread. */
    public static final int MAX_QUEUED = 64;
    /** The longest piece of peer text in a line. */
    public static final int PEER_TEXT_MAX = 120;
    /** The longest line. */
    public static final int LINE_MAX = 400;

    private static final class Bucket {
        double tokens = BURST;
        long lastMs;
        long held;
    }

    private final ConcurrentLinkedQueue<String> queue = new ConcurrentLinkedQueue<String>();
    private final Map<String, Bucket> buckets = new HashMap<String, Bucket>();
    private final LongSupplier clockMs;
    private long suppressed;
    private long nextFlushMs;

    public Notices() {
        this(new LongSupplier() {
            @Override
            public long getAsLong() {
                return System.nanoTime() / 1_000_000L;
            }
        });
    }

    /** With a clock in milliseconds (monotonic), for tests. */
    public Notices(LongSupplier clockMs) {
        this.clockMs = clockMs;
    }

    /** Adds a line of this kind if the kind's rate allows it; otherwise counts it. */
    public synchronized void add(String kind, String line) {
        long now = clockMs.getAsLong();
        Bucket b = bucket(kind, now);
        if (b.tokens < 1) {
            b.held++;
            suppressed++;
            return;
        }
        b.tokens -= 1;
        if (b.held > 0) {
            enqueue(heldLine(kind, b.held));
            b.held = 0;
        }
        enqueue(line);
    }

    /**
     * Reports the lines held back of every kind that may speak again. Cheap to call often: it looks at the kinds at most every
     * half second.
     */
    public synchronized void flush() {
        long now = clockMs.getAsLong();
        if (now - nextFlushMs < 0) return;
        nextFlushMs = now + 500;
        for (Map.Entry<String, Bucket> e : buckets.entrySet()) {
            Bucket b = e.getValue();
            if (b.held == 0) continue;
            refill(b, now);
            if (b.tokens < 1) continue;
            b.tokens -= 1;
            enqueue(heldLine(e.getKey(), b.held));
            b.held = 0;
        }
    }

    /** Lines held back or dropped since the start; {@code /link status} shows it. */
    public synchronized long suppressed() {
        return suppressed;
    }

    public String poll() {
        return queue.poll();
    }

    public String peek() {
        return queue.peek();
    }

    public boolean isEmpty() {
        return queue.isEmpty();
    }

    public int size() {
        return queue.size();
    }

    public void clear() {
        queue.clear();
    }

    private Bucket bucket(String kind, long now) {
        Bucket b = buckets.get(kind);
        if (b == null) {
            b = new Bucket();
            b.lastMs = now;
            buckets.put(kind, b);
        }
        refill(b, now);
        return b;
    }

    private static void refill(Bucket b, long now) {
        long dt = now - b.lastMs;
        if (dt <= 0) return;
        b.tokens = Math.min(BURST, b.tokens + (double) dt / REFILL_MS);
        b.lastMs = now;
    }

    private void enqueue(String line) {
        if (queue.size() >= MAX_QUEUED) {
            suppressed++;
            return;
        }
        queue.add(clean(line, LINE_MAX));
    }

    private static String heldLine(String kind, long n) {
        return n + " more \"" + kind + "\" notice" + (n == 1 ? " was" : "s were") + " not shown (too many; /link status counts them)";
    }

    /** Text that came from the peer, ready to go into a line: cleaned and cut to {@link #PEER_TEXT_MAX}. {@code null} stays "null". */
    public static String peerText(String s) {
        return clean(String.valueOf(s), PEER_TEXT_MAX);
    }

    /**
     * Removes control characters (C0, DEL, C1), Unicode format characters (bidirectional overrides, zero-width ones) and
     * Minecraft formatting codes (the section sign {@code §} and the character after it), then cuts the text to {@code max} characters (the last three
     * being "..." when it was cut), never between the two halves of a surrogate pair.
     */
    public static String clean(String s, int max) {
        StringBuilder b = new StringBuilder(Math.min(s.length(), max + 1));
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u00a7') {
                i++; // the code's letter goes with it
                continue;
            }
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) continue;
            b.append(c);
        }
        if (b.length() <= max) return b.toString();
        int cut = Math.max(0, max - 3);
        if (cut > 0 && Character.isLowSurrogate(b.charAt(cut)) && Character.isHighSurrogate(b.charAt(cut - 1))) cut--;
        return b.substring(0, cut) + "...";
    }
}
