package dev.patodois.minecraftlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CollisionBuilderTest {
    static final double[][] FULL = {{0, 0, 0, 1, 1, 1}};
    static final double[][] SLAB = {{0, 0, 0, 1, 0.5, 1}};
    /** An oak stair facing south: a bottom slab and the upper half of the north half... (Minecraft: two boxes). */
    static final double[][] STAIRS = {{0, 0, 0, 1, 0.5, 1}, {0, 0.5, 0.5, 1, 1, 1}};

    static final class Map3 implements CollisionBuilder.Shapes {
        final Map<String, double[][]> blocks = new HashMap<>();

        Map3 put(int x, int y, int z, double[][] shape) {
            blocks.put(x + "," + y + "," + z, shape);
            return this;
        }

        @Override
        public double[][] boxesAt(int x, int y, int z) {
            return blocks.get(x + "," + y + "," + z);
        }
    }

    static List<float[]> build(Map3 world) {
        CollisionBuilder b = new CollisionBuilder(0, 0, 0, 4);
        for (int layer = 0; layer < b.layers(); layer++) b.scanLayer(world, layer);
        return b.triangles();
    }

    static double area(float[] t) {
        double[] n = CollisionBuilder.normal(t);
        return 0.5 * Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
    }

    static double totalArea(List<float[]> tris) {
        double a = 0;
        for (float[] t : tris) a += area(t);
        return a;
    }

    /** Every triangle must face away from the solid: a step of 1e-3 along the normal leaves every box. */
    static void assertOutward(List<float[]> tris, int bx, int by, int bz, double[][] shape) {
        for (float[] t : tris) {
            double[] n = CollisionBuilder.normal(t);
            double len = Math.sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
            double cx = (t[0] + t[3] + t[6]) / 3 + n[0] / len * 1e-3 - bx;
            double cy = (t[1] + t[4] + t[7]) / 3 + n[1] / len * 1e-3 - by;
            double cz = (t[2] + t[5] + t[8]) / 3 + n[2] / len * 1e-3 - bz;
            for (double[] b : shape) {
                boolean inside = cx > b[0] && cx < b[3] && cy > b[1] && cy < b[4] && cz > b[2] && cz < b[5];
                assertTrue(!inside, "triangle faces into the solid: normal " + java.util.Arrays.toString(n));
            }
        }
    }

    @Test
    void fullBlockIsTwelveOutwardTriangles() {
        List<float[]> tris = build(new Map3().put(0, 0, 0, FULL));
        assertEquals(12, tris.size());
        assertEquals(6.0, totalArea(tris), 1e-9);
        assertOutward(tris, 0, 0, 0, FULL);
        // the top face really is at y = 1 with its normal up
        long up = tris.stream().filter(t -> CollisionBuilder.normal(t)[1] > 0.5).count();
        assertEquals(2, up);
        for (float[] t : tris) {
            double[] n = CollisionBuilder.normal(t);
            if (n[1] > 0.5) {
                assertEquals(1f, t[1]);
                assertEquals(1f, t[4]);
                assertEquals(1f, t[7]);
            }
        }
    }

    @Test
    void slabHasHalfHeightSidesAndTopAtHalf() {
        List<float[]> tris = build(new Map3().put(0, 0, 0, SLAB));
        assertEquals(12, tris.size());
        assertEquals(1 + 1 + 4 * 0.5, totalArea(tris), 1e-9);
        assertOutward(tris, 0, 0, 0, SLAB);
        for (float[] t : tris) {
            if (CollisionBuilder.normal(t)[1] > 0.5) assertEquals(0.5f, t[1]);
        }
    }

    @Test
    void stairsAreTwoBoxesWithOutwardFaces() {
        List<float[]> tris = build(new Map3().put(0, 0, 0, STAIRS));
        // tread + step + riser + back + front + bottom + both L-shaped sides; the faces where the two boxes
        // touch (the slab's top under the step) are cut away
        assertEquals(1 + 0.5 + 0.5 + 0.5 + 1 + 0.5 + 1.5, totalArea(tris), 1e-9);
        assertOutward(tris, 0, 0, 0, STAIRS);
        // the step: a vertical face at z = 0.5 looking toward -Z, from y 0.5 to 1
        boolean riser = tris.stream().anyMatch(t -> CollisionBuilder.normal(t)[2] < -0.1 && t[2] == 0.5f && t[5] == 0.5f && t[8] == 0.5f);
        assertTrue(riser);
    }

    @Test
    void facesBehindFullBlocksAreCulled() {
        Map3 w = new Map3().put(0, 0, 0, FULL).put(1, 0, 0, FULL);
        List<float[]> tris = build(w);
        // two cubes side by side = a 2x1x1 box: 10 faces, 20 triangles, area 10
        assertEquals(20, tris.size());
        assertEquals(10.0, totalArea(tris), 1e-9);
        // a slab beside a full block: its side facing the block is hidden, the others stay
        List<float[]> slab = build(new Map3().put(0, 0, 0, FULL).put(1, 0, 0, SLAB));
        assertEquals(12 + 10, slab.size()); // cube 6 faces (the slab does not cover its side) + slab 5 faces (the one against the cube is hidden)
    }

    @Test
    void aGroundOfFullBlocksOnlyHasItsTopAndTheRim() {
        Map3 w = new Map3();
        for (int x = -3; x <= 3; x++) for (int z = -3; z <= 3; z++) for (int y = -2; y <= 0; y++) w.put(x, y, z, FULL);
        List<float[]> tris = build(w);
        // 7x7 slab 3 deep, volume cut by the scan radius sphere is a bit smaller than the cube: top face + sides + bottom
        long tops = tris.stream().filter(t -> CollisionBuilder.normal(t)[1] > 0.5).count();
        assertEquals(2 * 49, tops);
        // no triangle faces down inside the ground except the very bottom layer
        for (float[] t : tris) {
            if (CollisionBuilder.normal(t)[1] < -0.5) assertEquals(-2f, t[1], "downward faces only on the lowest layer");
        }
    }

    @Test
    void mirroringMapsKeepCounterClockwise() {
        List<float[]> tris = build(new Map3().put(0, 0, 0, FULL));
        Mapping flip = new Mapping(false, true, 1.0, new double[] {0, 0, 0});
        List<float[]> mapped = CollisionBuilder.map(tris, flip);
        assertEquals(tris.size(), mapped.size());
        // the block now spans z in [-1, 0]; still outward-facing triangles
        double[][] shape = {{0, 0, -1, 1, 1, 0}};
        assertOutward(mapped, 0, 0, 0, shape);
        // identity map returns the same list
        assertTrue(CollisionBuilder.map(tris, Mapping.IDENTITY) == tris);
    }

    @Test
    void hashChangesWhenTheWorldChanges() {
        long a = CollisionBuilder.hash(build(new Map3().put(0, 0, 0, FULL)));
        long b = CollisionBuilder.hash(build(new Map3().put(0, 0, 0, FULL)));
        long c = CollisionBuilder.hash(build(new Map3().put(0, 0, 0, SLAB)));
        assertEquals(a, b);
        assertTrue(a != c);
    }

    @Test
    void aSolidWithinTheAnnouncedSphereIsNotLeftOutWhenTheCentreIsFractional() {
        // The snapshot announces the player's exact position and the radius. The player stands at (0.99, 0.99, 0.99), radius 2:
        // the near face of the block (2, 2, 1) is about 1.43 m away, inside the sphere, yet the block's centre is 3 blocks from the
        // centre of the block the player is in.
        double px = 0.99, py = 0.99, pz = 0.99;
        double nearest = Math.sqrt(sq(2 - px) + sq(2 - py) + sq(1 - pz));
        assertTrue(nearest < 2, "the block touches the sphere: " + nearest);
        CollisionBuilder b = CollisionBuilder.around(px, py, pz, 2);
        Map3 world = new Map3().put(2, 2, 1, FULL);
        for (int layer = 0; layer < b.layers(); layer++) b.scanLayer(world, layer);
        assertEquals(12, b.triangles().size(), "the block inside the announced radius is part of the snapshot");
    }

    @Test
    void aBlockInsideTheGridButBeyondTheSphereStaysOut() {
        // Radius 3 around (0.5, 0.5, 0.5): block (3, 0, 0) touches the sphere (its face is 2.5 m away); block (3, 3, 3) is inside the
        // grid of -3..3 but its nearest point is 4.3 m away. Two blocks that do not touch would each add 12 triangles.
        CollisionBuilder b = CollisionBuilder.around(0.5, 0.5, 0.5, 3);
        Map3 world = new Map3().put(3, 0, 0, FULL).put(3, 3, 3, FULL);
        for (int layer = 0; layer < b.layers(); layer++) b.scanLayer(world, layer);
        assertEquals(12, b.triangles().size(), "only the block that touches the sphere was read");
    }

    @Test
    void aFenceUnderTheSphereIsReadWhenItsTopReachesIn() {
        // Radius 2 around (0.5, 0.1, 0.5). The block (0, -3, 0) ends 2.1 m below the centre, beyond the radius, but a fence post
        // in it is 1.5 high: its top is 1.6 m below the centre, inside the sphere.
        double[][] fence = {{0.375, 0, 0.375, 0.625, 1.5, 0.625}};
        CollisionBuilder b = CollisionBuilder.around(0.5, 0.1, 0.5, 2);
        for (int layer = 0; layer < b.layers(); layer++) b.scanLayer(new Map3().put(0, -3, 0, fence), layer);
        assertEquals(12, b.triangles().size(), "the post that reaches into the sphere is part of the snapshot");
        // a post two blocks under the cube is beyond what is looked for (the tallest box in the game reaches 0.5 above its block)
        CollisionBuilder far = CollisionBuilder.around(0.5, 0.1, 0.5, 2);
        for (int layer = 0; layer < far.layers(); layer++) far.scanLayer(new Map3().put(0, -4, 0, fence), layer);
        assertEquals(0, far.triangles().size());
    }

    /**
     * A block the world cannot tell (its chunk is not loaded) is neither solid nor empty: it is left out, and the radius the
     * snapshot announces shrinks to the distance of the nearest such block (CONTRACT 9.5: complete within radius), the way the size
     * cap does for dropped triangles. The guest is never told that an unloaded chunk is air.
     */
    @Test
    void anUnknownBlockShrinksTheAnnouncedRadius() {
        Map3 world = new Map3().put(0, -1, 0, FULL).put(3, 0, 0, CollisionBuilder.UNKNOWN).put(-2, -1, 0, FULL);
        CollisionBuilder b = CollisionBuilder.around(0.5, 0.5, 0.5, 16);
        for (int layer = 0; layer < b.layers(); layer++) b.scanLayer(world, layer);
        // the cell of block (3, 0, 0) starts 2.5 m from the centre along x
        assertTrue(b.coveredRadius() < 2.5 && b.coveredRadius() > 2.49, "covered " + b.coveredRadius());
        assertTrue(b.partial());
        assertEquals(2 * 6 * 2, b.triangles().size(), "the two known blocks are there, the unknown one is not");

        CollisionBuilder whole = CollisionBuilder.around(0.5, 0.5, 0.5, 16);
        for (int layer = 0; layer < whole.layers(); layer++) whole.scanLayer(new Map3().put(0, -1, 0, FULL), layer);
        assertEquals(16.0, whole.coveredRadius());
        assertTrue(!whole.partial());

        // the player's own block unknown (right after a teleport): nothing is claimed
        CollisionBuilder none = CollisionBuilder.around(0.5, 0.5, 0.5, 16);
        CollisionBuilder.Shapes dark = (x, y, z) -> CollisionBuilder.UNKNOWN;
        for (int layer = 0; layer < none.layers(); layer++) none.scanLayer(dark, layer);
        assertEquals(0.0, none.coveredRadius());
        assertEquals(0, none.triangles().size());
    }

    private static double sq(double v) {
        return v * v;
    }
}
