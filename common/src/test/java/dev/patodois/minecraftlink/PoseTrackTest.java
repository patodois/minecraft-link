package dev.patodois.minecraftlink;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.patodois.rewritelink.Quat;
import dev.patodois.rewritelink.Wire;
import org.junit.jupiter.api.Test;

class PoseTrackTest {
    private static Wire.Pose pose(long timeUs, float x, float vx, int flags) {
        return new Wire.Pose(1, flags, timeUs, new float[] {x, 0, 0}, new float[] {0, 0, 0, 1}, new float[] {1, 1, 1},
                new float[] {vx, 0, 0}, new float[3]);
    }

    /** interp_delay_ms goes up to 1000: at a guest's 60 Hz the track must still hold samples on both sides of now - 1000 ms. */
    @Test
    void theTrackCoversTheLongestInterpolationDelay() {
        PoseTrack t = new PoseTrack();
        long t0 = 10_000_000, step = 16_667;
        int n = 90; // 1.5 s at 60 Hz, x grows 1 m per sample
        for (int i = 0; i < n; i++) t.add(pose(t0 + i * step, i, 0, 0));
        long newest = t0 + (n - 1) * step;
        for (long delay : new long[] {500_000, 1_000_000}) {
            long at = newest - delay;
            double x = t.at(at).translation()[0];
            double expected = (double) (at - t0) / step;
            assertEquals(expected, x, 1e-3, "the pose " + delay / 1000 + " ms back is interpolated, not the oldest one kept");
        }
        // samples far older than any delay are let go: the track stays small at a high rate
        PoseTrack fast = new PoseTrack();
        for (int i = 0; i < 10_000; i++) fast.add(pose(t0 + i * 1_000L, i, 0, 0)); // 1000 Hz for 10 s
        assertTrue(fast.size() <= PoseTrack.MAX_SAMPLES, "kept " + fast.size());
    }

    @Test
    void aNonFiniteScaleIsIgnored() {
        PoseTrack t = new PoseTrack();
        float[] rot = {0, 0, 0, 1};
        t.add(new Wire.Pose(1, 0, 1_000_000, new float[3], rot, new float[] {2, 2, 2}, new float[3], new float[3]));
        t.add(new Wire.Pose(1, 0, 1_100_000, new float[3], rot, new float[] {Float.NaN, 1, 1}, new float[3], new float[3]));
        t.add(new Wire.Pose(1, 0, 1_200_000, new float[3], rot, new float[] {1, Float.POSITIVE_INFINITY, 1}, new float[3], new float[3]));
        for (long us = 900_000; us < 1_400_000; us += 50_000) {
            for (float v : t.at(us).scale()) assertEquals(2f, v, "scale at " + us + " stays the last finite one");
        }
        // before any finite scale the entity is drawn at scale 1
        PoseTrack u = new PoseTrack();
        u.add(new Wire.Pose(1, 0, 1_000_000, new float[3], rot, new float[] {Float.NaN, Float.NaN, Float.NaN}, new float[3], new float[3]));
        assertEquals(1f, u.at(1_000_000).scale()[0]);
    }

    @Test
    void aPoseWithANonFinitePositionIsDropped() {
        PoseTrack t = new PoseTrack();
        float[] one = {1, 1, 1};
        t.add(new Wire.Pose(1, 0, 1_000_000, new float[] {Float.NaN, 0, 0}, new float[] {0, 0, 0, 1}, one, new float[3], new float[3]));
        t.add(new Wire.Pose(1, 0, 1_000_000, new float[3], new float[] {0, 0, 0, Float.NaN}, one, new float[3], new float[3]));
        assertNull(t.at(1_000_000));
        // an infinite velocity must not poison the extrapolation
        t.add(new Wire.Pose(1, 0, 1_000_000, new float[3], new float[] {0, 0, 0, 1}, one, new float[] {Float.POSITIVE_INFINITY, 0, 0}, new float[3]));
        assertEquals(0.0, t.at(1_100_000).translation()[0], 1e-9);
    }

    @Test
    void interpolatesBetweenTheTwoSamplesAroundTheTime() {
        PoseTrack t = new PoseTrack();
        t.add(pose(1_000_000, 0, 10, 0));
        t.add(pose(1_100_000, 1, 10, 0));
        assertEquals(0.5, t.at(1_050_000).translation()[0], 1e-6);
        assertEquals(0.0, t.at(900_000).translation()[0], 1e-6, "before the first sample");
    }

    @Test
    void extrapolatesWithVelocityButNotForever() {
        PoseTrack t = new PoseTrack();
        t.add(pose(1_000_000, 5, 10, 0));
        assertEquals(5 + 10 * 0.1, t.at(1_100_000).translation()[0], 1e-6);
        assertEquals(5 + 10 * 0.25, t.at(9_000_000).translation()[0], 1e-6, "capped at 250 ms");
    }

    @Test
    void teleportIsNotInterpolated() {
        PoseTrack t = new PoseTrack();
        t.add(pose(1_000_000, 0, 0, 0));
        t.add(pose(1_100_000, 100, 0, Wire.POSE_TELEPORT));
        assertEquals(0, t.at(1_099_000).translation()[0], 1e-6);
        assertEquals(100, t.at(1_100_000).translation()[0], 1e-6);
    }

    @Test
    void outOfOrderSamplesAreSorted() {
        PoseTrack t = new PoseTrack();
        t.add(pose(1_100_000, 1, 0, 0));
        t.add(pose(1_000_000, 0, 0, 0));
        assertEquals(0.25, t.at(1_025_000).translation()[0], 1e-6);
        assertEquals(1_100_000, t.newest().timeUs());
    }

    @Test
    void rotationsSlerp() {
        PoseTrack t = new PoseTrack();
        Wire.Pose a = pose(0, 0, 0, 0);
        float[] qb = Quat.axisAngle(new float[] {0, 1, 0}, (float) Math.PI / 2);
        Wire.Pose b = new Wire.Pose(1, 0, 1_000_000, new float[3], qb, new float[] {1, 1, 1}, new float[3], new float[3]);
        t.add(a);
        t.add(b);
        float[] mid = t.at(500_000).rotation();
        float[] f = Quat.rotate(mid, new float[] {0, 0, 1});
        assertEquals(Math.sin(Math.PI / 4), f[0], 1e-5);
        assertEquals(Math.cos(Math.PI / 4), f[2], 1e-5);
    }

    @Test
    void emptyTrackHasNoSample() {
        assertNull(new PoseTrack().at(1));
    }

    private static Wire.Pose extreme(long timeUs, float x, float scale, float angularY) {
        return new Wire.Pose(1, 0, timeUs, new float[] {x, 0, 0}, new float[] {0, 0, 0, 1}, new float[] {scale, 1, 1}, new float[3],
                new float[] {0, angularY, 0});
    }

    @Test
    void aFiniteButHugeAngularVelocityStillGivesAFiniteRotation() {
        PoseTrack t = new PoseTrack();
        t.add(extreme(1_000_000, 0, 1, 1e20f));
        float[] r = t.at(1_050_000).rotation();
        for (float f : r) assertTrue(Float.isFinite(f), "rotation " + java.util.Arrays.toString(r));
    }

    @Test
    void interpolatingBetweenTwoLargeOppositePositionsDoesNotOverflow() {
        PoseTrack t = new PoseTrack();
        t.add(extreme(1_000_000, -Float.MAX_VALUE, 1, 0));
        t.add(extreme(1_100_000, Float.MAX_VALUE, 1, 0));
        assertEquals(0.0, t.at(1_050_000).translation()[0], 1.0);
    }

    @Test
    void interpolatingBetweenTwoLargeOppositeScalesDoesNotOverflow() {
        PoseTrack t = new PoseTrack();
        t.add(extreme(1_000_000, 0, -Float.MAX_VALUE, 0));
        t.add(extreme(1_100_000, 0, Float.MAX_VALUE, 0));
        assertEquals(0f, t.at(1_050_000).scale()[0], 1f);
    }

    @Test
    void aRotationThatIsNotAUnitQuaternionIsNormalisedBeforeItIsUsed() {
        // 90 degrees about +Y written with length 2: the front is +X (yaw -90), not what a quaternion of length 2 gives as it is
        PoseTrack t = new PoseTrack();
        t.add(new Wire.Pose(1, 0, 1_000_000, new float[3], new float[] {0, (float) Math.sqrt(2), 0, (float) Math.sqrt(2)}, new float[] {1, 1, 1},
                new float[3], new float[3]));
        for (long at : new long[] {1_000_000, 1_100_000}) {
            float[] r = t.at(at).rotation();
            float[] f = dev.patodois.rewritelink.Quat.rotate(r, new float[] {0, 0, 1});
            assertEquals(1.0, f[0], 1e-5, "front x at " + at);
            assertEquals(0.0, f[2], 1e-5, "front z at " + at);
        }
    }

    @Test
    void aRotationOfLengthZeroIsSkipped() {
        PoseTrack t = new PoseTrack();
        t.add(new Wire.Pose(1, 0, 1_000_000, new float[3], new float[4], new float[] {1, 1, 1}, new float[3], new float[3]));
        assertNull(t.at(1_000_000), "no pose from a rotation of length 0");
        t.add(pose(1_100_000, 3, 0, 0));
        assertEquals(3.0, t.at(1_100_000).translation()[0], 1e-9, "the next good one is taken");
    }
}
