package dev.patodois.minecraftlink.client;

import dev.patodois.minecraftlink.LinkSettings;
import dev.patodois.rewritelink.Control.Role;
import java.io.IOException;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns the (at most one) running {@link Session} and everything that follows the player's world. Game thread only, except where noted. */
public final class LinkManager {
    static final Logger LOG = LoggerFactory.getLogger("minecraft-link");
    public static final LinkManager INSTANCE = new LinkManager();
    /** The most link notices written to the chat and the log in one client tick. */
    static final int MESSAGES_PER_TICK = 4;

    LinkSettings settings = new LinkSettings();
    private volatile Session session;
    final CollisionScanner scanner = new CollisionScanner();
    final RemoteEntities remoteEntities = new RemoteEntities();
    final GuestPublisher guestPublisher = new GuestPublisher();
    final InputGate inputGate = new InputGate();
    final FrameOverlay frames = new FrameOverlay();
    private final SessionCloser closer = new SessionCloser();
    /** A {@code /link host|guest} that came while the previous link was still closing; started on the tick after the close ends. */
    private record PendingStart(Role role, Integer port) {}
    private PendingStart pending;

    private LinkManager() {}

    Session session() {
        return session;
    }

    private Path configFile = Path.of("minecraft-link.json");

    void setConfigFile(Path file) {
        configFile = file;
    }

    /**
     * Reads the config file. With an error in it the previous settings stay for {@code /link status}, the error is kept and returned,
     * and {@link #start} refuses to start a link until the file is fixed (see there). Returns null when the file was read.
     */
    String loadSettings() {
        try {
            settings = LinkSettings.load(configFile, LOG::info);
            return null;
        } catch (LinkSettings.ConfigException e) {
            LOG.warn("config not used: {}", e.getMessage());
            return e.getMessage();
        }
    }

    /** {@code /link host} / {@code /link guest}. Returns a line for the player. */
    String start(Role role, Integer port) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return "join a world first";
        if (session != null) return "already running (" + session.describe() + "); /link stop first";
        if (closer.busy()) {
            // The old link still holds its port and, with a token, would remove the new host's endpoint file at the end of its close.
            pending = new PendingStart(role, port);
            return "the previous link is still closing; the " + role.wire + " starts as soon as it has";
        }
        pending = null;
        // A broken file is not replaced by the defaults: they have token_auth off, so a typo anywhere in the file would turn off the
        // token the user asked for, and nothing else in it can be trusted either. The player is told here, in the chat.
        String configError = loadSettings();
        if (configError != null) return "not starting: the config file has an error, fix it and try again (" + configError + ")";
        if (port != null) settings.port = port;
        try {
            session = Session.open(role, settings, settings.guestName); // never the account name: see LinkSettings.guestName
        } catch (IOException e) {
            LOG.warn("could not start the link", e);
            return "could not start the " + role.wire + ": " + e.getMessage();
        }
        session.followGameTicks(); // heartbeats only while the game ticks (CONTRACT 7)
        scanner.reset();
        if (role == Role.HOST && settings.showFrames) frames.start(session);
        guestPublisher.reset();
        LOG.info("link started: {}", session.describe());
        return "link " + session.describe();
    }

    /** Stops the session without blocking the game thread: the bye and the drain happen on a helper thread. */
    String stop() {
        Session s = session;
        if (s == null) {
            if (pending == null) return "not running";
            pending = null;
            return "the pending start is cancelled";
        }
        session = null;
        finish(s, false);
        return "stopping the link (bye, then half-close)";
    }

    private void finish(Session s, boolean wait) {
        inputGate.release();
        remoteEntities.discardAll(s);
        frames.close();
        if (!wait) frames.releaseIfNeeded(); // on the game thread (the render thread): the textures and buffers go now; otherwise on the next frame
        scanner.release(); // do not keep the ClientLevel, the shape cache or a half-done scan
        closer.close(s, wait);
    }

    /** Game exit: close and wait a moment so the peer gets its bye. */
    public void shutdown() {
        pending = null;
        Session s = session;
        if (s == null) return;
        session = null;
        finish(s, true);
    }

    String status() {
        Session s = session;
        if (s == null) return "not running (config role: " + settings.role + ", port " + settings.port + ")";
        String f = s.role == Role.HOST ? "; frames drawn " + frames.framesShown + ", reprojected " + s.frames.framesReprojected()
                + (frames.noteFor(s).isEmpty() ? "" : " (" + frames.noteFor(s) + ")") + ", host depth convention " + CameraSampler.hostDepthKind
                + (CameraSampler.lastRewritten ? ", camera depth_range rewritten to " + CameraSampler.lastDepthRange : ", camera depth_range " + CameraSampler.lastDepthRange) : "";
        return s.describe() + f;
    }

    String focus(Role to) {
        Session s = session;
        if (s == null) return "not running";
        long peer = s.peerNumber; // read before the check: a request for this peer is never sent to the next one
        if (!s.isConnected()) return "no peer yet";
        s.setFocus(to, peer); // queued: the link thread sends it
        return s.role == Role.HOST ? "input focus given to the " + to.wire : "asked the host for the input focus";
    }

    // ------------------------------------------------------------------ events (game thread)

    public void onClientTick(Minecraft mc) {
        PendingStart p = pending;
        if (p != null && !closer.busy()) {
            pending = null;
            String line = start(p.role(), p.port());
            LOG.info("/link: {}", line);
            if (mc.player != null) mc.player.sendSystemMessage(Component.literal("[link] " + line));
        }
        Session s = session;
        if (s == null) return;
        s.gameTick();
        if (mc.level == null || mc.player == null) {
            // left the world: end the session politely
            session = null;
            LOG.info("left the world, closing the link");
            finish(s, false);
            return;
        }
        // A few lines per tick: the queue is bounded and limited per kind (Notices), and the rest waits for the next tick.
        String m;
        for (int i = 0; i < MESSAGES_PER_TICK && (m = s.messages.poll()) != null; i++) {
            LOG.info("{}", m);
            mc.player.sendSystemMessage(Component.literal("[link] " + m));
        }
        inputGate.tick(mc, s);
        if (s.role == Role.HOST) {
            scanner.tick(mc, s);
        } else {
            guestPublisher.tick(mc, s);
        }
    }

    /** Called on the render thread at the start of every frame's extraction, before entities are extracted. */
    public void beforeExtract(Minecraft mc) {
        frames.releaseIfNeeded(); // after /link stop or leaving the world there is no session, but the GPU objects must go
        Session s = session;
        if (s == null || s.role != Role.HOST || mc.level == null) return;
        remoteEntities.update(mc, s);
        frames.upload(mc, s);
    }

    /** Called on the render thread once per drawn frame, with the camera Minecraft is about to render with. */
    public void onLevelStart(Minecraft mc, net.minecraft.client.renderer.state.level.CameraRenderState camera) {
        Session s = session;
        if (s == null || s.role != Role.HOST || !s.isConnected()) return;
        CameraSampler.sample(mc, s, camera);
    }

    /** Render thread, end of the level's main pass. */
    public void onLevelEnd(Minecraft mc) {
        Session s = session;
        if (s == null || s.role != Role.HOST || !s.isConnected()) return;
        frames.draw(mc, s);
    }
}
