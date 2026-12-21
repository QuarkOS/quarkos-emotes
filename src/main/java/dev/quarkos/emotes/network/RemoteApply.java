package dev.quarkos.emotes.network;

import java.util.Map;

/** Late-join playback policy that does not depend on a client world. */
public final class RemoteApply {
    /** How long a remote pose may wait for its player entity before it is dropped. */
    public static final int ENTITY_GRACE_TICKS = 400;
    /** Hard upper bound on tracked remote player entries per client map. */
    public static final int MAX_TRACKED_PLAYERS = 256;
    /** How long a pending remote cue (waiting for world attach or resource reload) is kept. */
    public static final int PENDING_TTL_TICKS = 400;
    private RemoteApply() {}

    public static boolean keepWhileEntityMissing(int ticksWaiting) {
        return ticksWaiting <= ENTITY_GRACE_TICKS;
    }

    public static boolean keepPendingCue(int ageTicks) {
        return ageTicks >= 0 && ageTicks <= PENDING_TTL_TICKS;
    }

    /**
     * Pending cues should only be flushed on tick when the client level first attaches
     * (and otherwise only on resource reload), never replayed on every steady-state tick.
     */
    public static boolean shouldFlushPendingOnTick(boolean hadLevel, boolean hasLevel) {
        return !hadLevel && hasLevel;
    }

    /**
     * When connected to a server, only accept remote cues for players known to the
     * connection's online player list or currently loaded in the client level.
     */
    public static boolean acceptRemotePlayer(boolean hasConnection, boolean inOnlineList, boolean inLevel) {
        return !hasConnection || inOnlineList || inLevel;
    }

    /**
     * Insert into an insertion-ordered map while enforcing {@code maxEntries}, evicting
     * the oldest entry on overflow. Returns the evicted key, or {@code null} if none.
     */
    public static <K, V> K putBounded(Map<K, V> map, K key, V value, int maxEntries) {
        return putBounded(map, key, value, maxEntries, null);
    }

    /**
     * Insert into an insertion-ordered map while enforcing {@code maxEntries}, evicting
     * the oldest non-protected entry on overflow. Returns the evicted key, or {@code null} if none.
     */
    public static <K, V> K putBounded(Map<K, V> map, K key, V value, int maxEntries, K protectedKey) {
        if (maxEntries <= 0) return null;
        if (map.containsKey(key)) {
            map.put(key, value);
            return null;
        }
        K evicted = null;
        if (map.size() >= maxEntries) {
            var it = map.keySet().iterator();
            while (it.hasNext()) {
                K candidate = it.next();
                if (protectedKey == null || !protectedKey.equals(candidate)) {
                    evicted = candidate;
                    it.remove();
                    break;
                }
            }
            if (map.size() >= maxEntries) return null;
        }
        map.put(key, value);
        return evicted;
    }

    /**
     * A respawn, dimension change, or reconnect replaces the player entity.
     * The previous pose belongs to the old entity and must not stick to the new one.
     * The first time an entity is seen there is nothing to drop.
     */
    public static boolean dropOnEntityReplacement(boolean hadEntity, boolean sameObject, boolean alive) {
        return !alive || (hadEntity && !sameObject);
    }

    /**
     * Drop remote cues only when leaving a world that was already attached.
     * The first attach is that world, and a new local player object in the
     * same world (login/respawn bookkeeping) is not a new session.
     */
    public static boolean dropRemoteCues(boolean hadLevel, boolean levelChanged) {
        return hadLevel && levelChanged;
    }

    /**
     * A cue can arrive before the client has a connection object. Keep it across
     * the null to first-connection transition. A later connection change is a new session.
     */
    public static boolean retainCueOnConnectionChange(boolean hadConnection) {
        return !hadConnection;
    }
}
