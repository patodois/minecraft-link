package dev.patodois.minecraftlink;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParseException;
import org.junit.jupiter.api.Test;

class LinkSettingsTest {
    @Test
    void defaultsRoundTripThroughJson() {
        LinkSettings d = new LinkSettings();
        LinkSettings back = LinkSettings.parse(d.toJson());
        assertEquals("host", back.role);
        assertEquals(47800, back.port);
        assertFalse(back.flipX || back.flipZ);
        assertEquals(1.0, back.scale);
        assertArrayEquals(new double[] {0, 0, 0}, back.offset);
        assertEquals(16, back.collisionRadius);
        assertTrue(back.showFrames);
    }

    @Test
    void readsOverridesAndIgnoresUnknownKeys() {
        LinkSettings s = LinkSettings.parse("{\"role\":\"Guest\",\"port\":47900,\"flip_z\":true,\"scale\":0.5,\"offset\":[1,2,3],\"future\":7}");
        assertEquals("guest", s.role);
        assertEquals(47900, s.port);
        assertTrue(s.flipZ);
        assertEquals(0.5, s.mapping().scale);
        assertArrayEquals(new double[] {1, 2, 3}, s.offset);
    }

    @Test
    void heartbeatIsClampedToTheContractRange() {
        assertEquals(10, LinkSettings.parse("{\"heartbeat_ms\":1}").heartbeatMs);
        assertEquals(10000, LinkSettings.parse("{\"heartbeat_ms\":600000}").heartbeatMs);
        assertEquals(250, LinkSettings.parse("{\"heartbeat_ms\":250}").heartbeatMs);
    }

    @Test
    void rejectsNonsense() {
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"role\":\"spectator\"}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"port\":0}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"scale\":-1}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"offset\":[1,2]}"));
    }

    /** CONTRACT 9.3, 9.4: a sender writes finite numbers. The offset goes into every camera, pose and collision vertex. */
    @Test
    void rejectsNumbersThatAreNotFiniteOrOutOfRange() {
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"offset\":[NaN,0,0]}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"offset\":[0,Infinity,0]}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"offset\":[0,0,-Infinity]}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"collision_move_blocks\":-1}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"collision_move_blocks\":NaN}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"collision_move_blocks\":0}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"collision_move_blocks\":65}"));
        assertEquals(0.5, LinkSettings.parse("{\"collision_move_blocks\":0.5}").collisionMoveBlocks);
        // an entity id is a u32 on the wire (CONTRACT 8 spawn)
        assertEquals(4294967295L, LinkSettings.parse("{\"guest_entity\":4294967295}").guestEntity);
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"guest_entity\":4294967296}"));
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"guest_entity\":-1}"));
    }

    /** The guest's spawn carries this name, not the player's account name: with the token off any local process on the port reads it. */
    @Test
    void theGuestNameIsASettingThatDefaultsToNoAccountName() {
        assertEquals("Minecraft", new LinkSettings().guestName);
        assertEquals("Minecraft", LinkSettings.parse(new LinkSettings().toJson()).guestName);
        assertEquals("Steve", LinkSettings.parse("{\"guest_name\":\"Steve\"}").guestName);
        assertTrue(new LinkSettings().toJson().contains("\"guest_name\": \"Minecraft\""));
    }

    @Test
    void tokenSettingsAreOffByDefaultAndRoundTrip() {
        LinkSettings d = new LinkSettings();
        assertFalse(d.tokenAuth, "default OFF for compatibility");
        assertEquals("", d.endpointFile);
        LinkSettings back = LinkSettings.parse(d.toJson());
        assertFalse(back.tokenAuth);
        assertEquals("", back.endpointFile);
        LinkSettings s = LinkSettings.parse("{\"token_auth\":true,\"endpoint_file\":\"/tmp/x/minecraft-java.json\"}");
        assertTrue(s.tokenAuth);
        assertEquals(java.nio.file.Paths.get("/tmp/x/minecraft-java.json"), s.endpointPath());
        assertTrue(LinkSettings.parse(s.toJson()).tokenAuth);
        assertEquals("/tmp/x/minecraft-java.json", LinkSettings.parse(s.toJson()).endpointFile);
        // the token is never a setting
        assertFalse(d.toJson().contains("\"token\""));
    }

    /** A file with an error must not turn the token off: the defaults have token_auth false, so loading refuses instead of falling back. */
    @Test
    void aBrokenFileIsRefusedNotReplacedByTheDefaults(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path file = dir.resolve("minecraft-link.json");
        java.nio.file.Files.writeString(file, "{\"token_auth\":true,\"collision_radius\":100}");
        Exception e = assertThrows(Exception.class, () -> LinkSettings.load(file, w -> {}));
        assertTrue(e.getMessage().contains("collision_radius") && e.getMessage().contains(file.toString()), e.getMessage());
        java.nio.file.Files.writeString(file, "{\"token_auth\":true,");
        assertThrows(Exception.class, () -> LinkSettings.load(file, w -> {}));
        // a missing file is still written with the defaults and used
        java.nio.file.Path fresh = dir.resolve("sub").resolve("minecraft-link.json");
        assertFalse(LinkSettings.load(fresh, w -> {}).tokenAuth);
        assertTrue(java.nio.file.Files.isRegularFile(fresh));
        // and a good one is read
        java.nio.file.Files.writeString(file, "{\"token_auth\":true}");
        assertTrue(LinkSettings.load(file, w -> {}).tokenAuth);
    }

    @Test
    void rejectsAnEndpointFileThatIsNotAPath() {
        assertThrows(JsonParseException.class, () -> LinkSettings.parse("{\"endpoint_file\":\"a\\u0000b\"}"));
    }
}
