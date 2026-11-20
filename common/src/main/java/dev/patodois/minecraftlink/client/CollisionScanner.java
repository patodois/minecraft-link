package dev.patodois.minecraftlink.client;

import dev.patodois.minecraftlink.CollisionBuilder;
import dev.patodois.minecraftlink.CollisionSendGate;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Host side: keeps a snapshot of the block collision shapes around the player and offers it to the
 * link. Reading the world must happen on the game thread, so a scan is spread over several ticks
 * (a time budget per tick, about one millisecond); building the triangles, mapping them to link
 * space and hashing them happens on a helper thread, and the link thread sends the result.
 *
 * <p>A new scan starts when the player has moved {@code collision_move_blocks} from the last
 * snapshot's centre, or {@code collision_interval_ms} after the last scan started (this is how
 * block changes are noticed: Minecraft has no client-side block-change event to hook, so the area is
 * re-read and an unchanged result is not sent again, except as a refresh every five seconds).
 */
final class CollisionScanner implements CollisionBuilder.Shapes {
    private static final long BUDGET_NS = 1_000_000;
    private static final long REFRESH_MS = 5000;

    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "minecraft-link-collision");
        t.setDaemon(true);
        return t;
    });

    private CollisionBuilder building;
    private int layer;
    private int bx, by, bz;
    private long startedMs;
    private double lastX, lastY, lastZ;
    private boolean haveLast;
    private final CollisionSendGate gate = new CollisionSendGate();
    private ClientLevel level;
    private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
    private final IdentityHashMap<VoxelShape, double[][]> cache = new IdentityHashMap<>();
    private volatile boolean busy;
    /** The chunk last asked about in {@link #boxesAt} and whether the client had it; forgotten every tick (chunks arrive between ticks). */
    private int knownChunkX, knownChunkZ;
    private boolean knownChunkLoaded, haveKnownChunk;

    void reset() {
        building = null;
        haveLast = false;
        gate.reset();
        startedMs = 0;
        cache.clear();
    }

    /**
     * Lets go of the world: the scanner must not keep the {@link ClientLevel} (chunks, entities, block entities) alive
     * after the player left it or the link stopped. Game thread; also drops the shape cache and any scan in progress.
     */
    void release() {
        reset();
        level = null;
    }

    void tick(Minecraft mc, Session s) {
        if (!s.isConnected() || mc.player == null || mc.level == null) return;
        long now = System.currentTimeMillis();
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        if (building == null) {
            if (busy) return;
            boolean moved = !haveLast || Math.sqrt(sq(px - lastX) + sq(py - lastY) + sq(pz - lastZ)) >= s.settings.collisionMoveBlocks;
            boolean due = now - startedMs >= s.settings.collisionIntervalMs;
            if (!(moved && now - startedMs >= 100) && !due) return;
            bx = (int) Math.floor(px);
            by = (int) Math.floor(py);
            bz = (int) Math.floor(pz);
            building = CollisionBuilder.around(px, py, pz, s.settings.collisionRadius);
            layer = 0;
            startedMs = now;
            lastX = px;
            lastY = py;
            lastZ = pz;
            haveLast = true;
        }
        level = mc.level;
        haveKnownChunk = false;
        long t0 = System.nanoTime();
        while (layer < building.layers() && System.nanoTime() - t0 < BUDGET_NS) {
            building.scanLayer(this, layer++);
        }
        if (layer < building.layers()) return;
        CollisionBuilder done = building;
        building = null;
        level = null; // only needed while blocks are read; do not hold the world between scans
        busy = true;
        // The geometry was read around the exact position the player had when the scan started, so that is the snapshot's
        // centre too (the contract: the triangles within radius of center), not where the player has walked to while the scan ran.
        double cx = lastX, cy = lastY, cz = lastZ;
        worker.execute(() -> {
            try {
                List<float[]> world = done.triangles();
                List<float[]> link = CollisionBuilder.map(world, s.mapping);
                long hash = CollisionBuilder.hash(link);
                long t = System.currentTimeMillis();
                // Unique across sessions: a worker of the previous session that records after /link stop reset the gate cannot
                // match the first peer of the next session (sessionsSeen restarts at 1 in every Session).
                long session = s.peerNumber;
                if (gate.due(hash, t, session, REFRESH_MS)) {
                    double[] c = s.mapping.toLinkPos(cx, cy, cz);
                    // Blocks in chunks the client has not loaded were left out: the radius shrinks to just short of the nearest one,
                    // so the guest is told how far the snapshot is complete instead of taking those chunks for air.
                    double covered = done.coveredRadius() * s.mapping.scale;
                    float radius = (float) covered;
                    if (radius > covered) radius = Math.nextDown(radius);
                    if (done.partial()) s.notePartialCollision(radius);
                    s.offerCollision(new Session.CollisionOut(new float[] {(float) c[0], (float) c[1], (float) c[2]}, radius, link));
                    gate.sent(hash, t, session);
                }
            } catch (RuntimeException e) {
                LinkManager.LOG.warn("collision snapshot failed", e);
            } finally {
                busy = false;
            }
        });
    }

    private static double sq(double v) {
        return v * v;
    }

    @Override
    public double[][] boxesAt(int x, int y, int z) {
        int chunkX = x >> 4, chunkZ = z >> 4;
        if (!haveKnownChunk || chunkX != knownChunkX || chunkZ != knownChunkZ) {
            knownChunkX = chunkX;
            knownChunkZ = chunkZ;
            knownChunkLoaded = level.hasChunk(chunkX, chunkZ);
            haveKnownChunk = true;
        }
        // An unloaded chunk reads as air on the client; it is not known to be empty.
        if (!knownChunkLoaded) return CollisionBuilder.UNKNOWN;
        pos.set(x, y, z);
        BlockState st = level.getBlockState(pos);
        if (st.isAir()) return null;
        VoxelShape shape = st.getCollisionShape(level, pos);
        if (shape.isEmpty()) return null;
        double[][] boxes = cache.get(shape);
        if (boxes == null) {
            List<AABB> list = shape.toAabbs();
            boxes = new double[list.size()][];
            for (int i = 0; i < boxes.length; i++) {
                AABB b = list.get(i);
                boxes[i] = new double[] {b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ};
            }
            if (cache.size() < 4096) cache.put(shape, boxes);
        }
        return boxes;
    }
}
