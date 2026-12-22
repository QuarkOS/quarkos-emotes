package dev.quarkos.emotes.network;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RemoteApplyTest {
    @Test void missingEntityIsKeptLongEnoughForALateSpawnThenDropped() {
        assertTrue(RemoteApply.keepWhileEntityMissing(1));
        assertTrue(RemoteApply.keepWhileEntityMissing(RemoteApply.ENTITY_GRACE_TICKS));
        assertFalse(RemoteApply.keepWhileEntityMissing(RemoteApply.ENTITY_GRACE_TICKS + 1));
    }

    @Test void remoteCuesSurviveLoginAndDropOnALevelChange() {
        assertFalse(RemoteApply.dropRemoteCues(false, true));
        assertFalse(RemoteApply.dropRemoteCues(true, false));
        assertTrue(RemoteApply.dropRemoteCues(true, true));
    }

    @Test void replacementDropsAPoseAndTheFirstSightOfAnEntityDoesNot() {
        assertFalse(RemoteApply.dropOnEntityReplacement(false, false, true));
        assertFalse(RemoteApply.dropOnEntityReplacement(true, true, true));
        assertTrue(RemoteApply.dropOnEntityReplacement(true, false, true));
        assertTrue(RemoteApply.dropOnEntityReplacement(true, true, false));
    }

    @Test void firstConnectionKeepsACueThatArrivedEarly() {
        assertTrue(RemoteApply.retainCueOnConnectionChange(false));
        assertFalse(RemoteApply.retainCueOnConnectionChange(true));
    }

    @Test void pendingCueExpiresAfterTtl() {
        assertTrue(RemoteApply.keepPendingCue(0));
        assertTrue(RemoteApply.keepPendingCue(RemoteApply.PENDING_TTL_TICKS));
        assertFalse(RemoteApply.keepPendingCue(RemoteApply.PENDING_TTL_TICKS + 1));
        assertFalse(RemoteApply.keepPendingCue(-1));
    }

    @Test void boundedMapEnforcesCapacityAndEvictsOldestEntry() {
        Map<UUID, Integer> map = new LinkedHashMap<>();
        UUID first = new UUID(0L, 1L);
        UUID second = new UUID(0L, 2L);
        assertNull(RemoteApply.putBounded(map, first, 1, 2));
        assertNull(RemoteApply.putBounded(map, second, 2, 2));
        // Updating an existing key must not evict anything.
        assertNull(RemoteApply.putBounded(map, first, 10, 2));
        assertEquals(2, map.size());
        // Overflow evicts the oldest entry.
        UUID third = new UUID(0L, 3L);
        assertEquals(first, RemoteApply.putBounded(map, third, 3, 2));
        assertEquals(2, map.size());
        assertFalse(map.containsKey(first));
        assertTrue(map.containsKey(second));
        assertTrue(map.containsKey(third));
    }

    @Test void boundedMapPreservesProtectedKeyAndCapsAtMaxTrackedPlayers() {
        Map<UUID, Integer> map = new LinkedHashMap<>();
        UUID local = new UUID(0L, 0L);
        RemoteApply.putBounded(map, local, 0, RemoteApply.MAX_TRACKED_PLAYERS, local);
        for (int i = 1; i <= RemoteApply.MAX_TRACKED_PLAYERS + 100; i++) {
            RemoteApply.putBounded(map, new UUID(0L, i), i, RemoteApply.MAX_TRACKED_PLAYERS, local);
        }
        assertEquals(RemoteApply.MAX_TRACKED_PLAYERS, map.size());
        assertTrue(map.containsKey(local));
    }

    @Test void remoteIdValidationMatchesProtocolGuardRules() {
        assertTrue(ProtocolGuard.validId(""));
        assertTrue(ProtocolGuard.validId("test:wave"));
        assertTrue(ProtocolGuard.validId("quarkos_emotes:sub/dance_1.0-a"));
        assertFalse(ProtocolGuard.validId(null));
        assertFalse(ProtocolGuard.validId("bad id"));
        assertFalse(ProtocolGuard.validId("no_namespace"));
        assertFalse(ProtocolGuard.validId("TEST:wave"));
        assertFalse(ProtocolGuard.validId("x:" + "a".repeat(ProtocolGuard.MAX_ID_LENGTH)));
    }

    @Test void pendingCuesFlushOnlyOnFirstLevelAttachAndNotEveryTick() {
        assertFalse(RemoteApply.shouldFlushPendingOnTick(false, false));
        assertTrue(RemoteApply.shouldFlushPendingOnTick(false, true));
        // Steady-state ticks must not replay unknown pending emote IDs.
        assertFalse(RemoteApply.shouldFlushPendingOnTick(true, true));
        assertFalse(RemoteApply.shouldFlushPendingOnTick(true, false));
    }

    @Test void unknownUuidIsRejectedWhenConnectionIsPresent() {
        // Connected: reject unknown UUIDs not in online list or level.
        assertFalse(RemoteApply.acceptRemotePlayer(true, false, false));
        // Connected: allow online player even before entity spawns (late-join grace).
        assertTrue(RemoteApply.acceptRemotePlayer(true, true, false));
        // Connected: allow loaded level player.
        assertTrue(RemoteApply.acceptRemotePlayer(true, false, true));
        // Pre-connection race: allow early cue (still bounded by map capacity).
        assertTrue(RemoteApply.acceptRemotePlayer(false, false, false));
    }
}
