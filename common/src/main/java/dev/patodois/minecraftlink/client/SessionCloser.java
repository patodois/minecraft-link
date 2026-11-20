package dev.patodois.minecraftlink.client;

/**
 * Closes sessions on a helper thread (despawn, bye, half-close, drain: a fraction of a second) and remembers the last one, so that
 * a new link is not started while an old one is still closing. Starting beside it fails twice over: the old host still holds its
 * control port until the drain ends, and link-java 0.3.0 removes the endpoint file at the end of the close whoever wrote it last,
 * so a new token host's file would disappear and its token guests would wait for ever. (Removing the file only while it still
 * holds this host's port and token is link-java's part; its 0.3.0 does not do it yet.)
 *
 * <p>The game thread calls {@link #close} and {@link #busy}.
 */
final class SessionCloser {
    /** How long game exit waits for the bye to get out. */
    static final long EXIT_WAIT_MS = 2000;

    private volatile Thread last;

    /** Starts closing {@code s}; with {@code wait} (game exit) joins it for at most {@link #EXIT_WAIT_MS}. Returns the helper thread. */
    Thread close(Session s, boolean wait) {
        Thread t = new Thread(() -> {
            s.closeBlocking();
            LinkManager.LOG.info("link closed ({} cameras, {} collision snapshots, {} poses sent)", s.camerasSent.get(), s.collisionsSent.get(),
                    s.posesSent.get());
        }, "minecraft-link-close");
        t.setDaemon(true);
        last = t;
        t.start();
        if (wait) {
            try {
                t.join(EXIT_WAIT_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return t;
    }

    /** Whether the last session handed to {@link #close} is still closing. */
    boolean busy() {
        Thread t = last;
        return t != null && t.isAlive();
    }
}
