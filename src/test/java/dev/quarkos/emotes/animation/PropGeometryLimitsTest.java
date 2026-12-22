package dev.quarkos.emotes.animation;

import java.io.StringReader;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PropGeometryLimitsTest {
    private static String geoJson(String bonesJson) {
        return "{\"format_version\":\"1.12.0\",\"minecraft:geometry\":[{\"description\":{\"texture_width\":16,\"texture_height\":16},\"bones\":[" + bonesJson + "]}]}";
    }

    private static String chainedBonesJson(int count, String rootParent) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"b").append(i).append('"');
            if (i == 0 && rootParent != null) {
                sb.append(",\"parent\":\"").append(rootParent).append('"');
            } else if (i > 0) {
                sb.append(",\"parent\":\"b").append(i - 1).append('"');
            }
            sb.append('}');
        }
        return sb.toString();
    }

    @Test void acceptsValidMultiLevelHierarchyAndPlayerBoneRootAtMaxDepth() {
        // Root-null chain: b0 (depth 0) <- b1 (depth 1) <- ... <- b32 (depth 32)
        String rootNullJson = geoJson(chainedBonesJson(PropGeometry.MAX_PARENT_DEPTH + 1, null));
        PropGeometry geo = PropGeometry.parse(new StringReader(rootNullJson), "test:prop.png").getFirst();
        assertEquals(PropGeometry.MAX_PARENT_DEPTH + 1, geo.bones().size());
        assertSame(geo.bones().getFirst(), geo.boneByName("b0"));
        assertSame(geo.bones().getLast(), geo.boneByName("b" + PropGeometry.MAX_PARENT_DEPTH));
        assertNull(geo.boneByName("missing"));

        // Player-bone-parented chain: right_arm <- b0 (depth 1) <- ... <- b31 (depth 32)
        String playerRootJson = geoJson(chainedBonesJson(PropGeometry.MAX_PARENT_DEPTH, "right_arm"));
        PropGeometry attached = PropGeometry.parse(new StringReader(playerRootJson), "test:prop.png").getFirst();
        assertEquals(PropGeometry.MAX_PARENT_DEPTH, attached.bones().size());
        assertEquals("right_arm", attached.boneByName("b0").parent());
    }

    @Test void rejectsExcessiveParentDepthForRootNullAndPlayerBoneRoots() {
        // Root-null chain with depth 33 (34 bones: b0..b33)
        String tooDeepNull = geoJson(chainedBonesJson(PropGeometry.MAX_PARENT_DEPTH + 2, null));
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(tooDeepNull), "test:prop.png"));

        // Player-bone-parented chain with depth 33 (33 bones: right_arm <- b0..b32)
        String tooDeepPlayer = geoJson(chainedBonesJson(PropGeometry.MAX_PARENT_DEPTH + 1, "right_arm"));
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(tooDeepPlayer), "test:prop.png"));
    }

    @Test void rejectsSelfTwoNodeAndMultiNodeCycles() {
        String selfCycle = geoJson("{\"name\":\"a\",\"parent\":\"a\"}");
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(selfCycle), "test:prop.png"));

        String twoCycle = geoJson("{\"name\":\"a\",\"parent\":\"b\"},{\"name\":\"b\",\"parent\":\"a\"}");
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(twoCycle), "test:prop.png"));

        String threeCycle = geoJson("{\"name\":\"root\"},{\"name\":\"a\",\"parent\":\"c\"},{\"name\":\"b\",\"parent\":\"a\"},{\"name\":\"c\",\"parent\":\"b\"}");
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(threeCycle), "test:prop.png"));
    }

    @Test void rejectsMissingParent() {
        String missing = geoJson("{\"name\":\"child\",\"parent\":\"nonexistent\"}");
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(missing), "test:prop.png"));
    }

    @Test void rejectsExcessiveGeometryBoneAndCubeCounts() {
        // Excessive geometries
        StringBuilder geos = new StringBuilder("{\"format_version\":\"1.12.0\",\"minecraft:geometry\":[");
        for (int i = 0; i < PropGeometry.MAX_GEOMETRIES + 1; i++) {
            if (i > 0) geos.append(',');
            geos.append("{\"description\":{\"texture_width\":16,\"texture_height\":16},\"bones\":[]}");
        }
        geos.append("]}");
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(geos.toString()), "test:prop.png"));

        // Excessive bones (flat, no parent chain)
        StringBuilder manyBones = new StringBuilder();
        for (int i = 0; i < PropGeometry.MAX_BONES + 1; i++) {
            if (i > 0) manyBones.append(',');
            manyBones.append("{\"name\":\"b").append(i).append("\"}");
        }
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(geoJson(manyBones.toString())), "test:prop.png"));

        // Excessive cubes
        StringBuilder manyCubes = new StringBuilder("{\"name\":\"root\",\"cubes\":[");
        for (int i = 0; i < PropGeometry.MAX_CUBES + 1; i++) {
            if (i > 0) manyCubes.append(',');
            manyCubes.append("{\"origin\":[0,0,0],\"size\":[1,1,1],\"uv\":[0,0]}");
        }
        manyCubes.append("]}");
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(geoJson(manyCubes.toString())), "test:prop.png"));
    }

    @Test void rejects2000BoneChainedGeometryQuicklyWithoutStalling() {
        String json = geoJson(chainedBonesJson(2000, null));
        long startNanos = System.nanoTime();
        assertThrows(IllegalArgumentException.class, () -> PropGeometry.parse(new StringReader(json), "test:prop.png"));
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertTrue(elapsedMs < 100, "Expected fast rejection (< 100 ms), took " + elapsedMs + " ms");
    }

    @Test void parsesMaxBonesWithShallowHierarchyInLinearTime() {
        // 256 bones arranged as 8 chains of depth 31 (valid)
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < PropGeometry.MAX_BONES; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"b").append(i).append('"');
            if (i % 32 != 0) {
                sb.append(",\"parent\":\"b").append(i - 1).append('"');
            }
            sb.append('}');
        }
        String json = geoJson(sb.toString());
        long startNanos = System.nanoTime();
        PropGeometry geo = PropGeometry.parse(new StringReader(json), "test:prop.png").getFirst();
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        assertEquals(PropGeometry.MAX_BONES, geo.bones().size());
        assertTrue(elapsedMs < 100, "Expected linear-time parse (< 100 ms), took " + elapsedMs + " ms");
    }

    @Test void iterativeVisibleHandlesMultiLevelChainsAndPlayerParents() {
        String json = geoJson(chainedBonesJson(10, "right_arm"));
        PropGeometry geo = PropGeometry.parse(new StringReader(json), "test:prop.png").getFirst();
        PropGeometry.Bone leaf = geo.boneByName("b9");

        // All visible when no ancestor is scaled to zero
        Emote visibleEmote = new EmoteParser().parse(
                new StringReader("{\"animations\":{\"test\":{\"animation_length\":2,\"bones\":{\"b4\":{\"scale\":1}}}}}"),
                "test").emotes().getFirst();
        EmotePlayer pVisible = new EmotePlayer(visibleEmote);
        pVisible.seek(0.5);
        assertTrue(geo.visible(leaf, pVisible, 0));

        // Hidden when mid-chain ancestor b4 has scale 0
        Emote hiddenAncestor = new EmoteParser().parse(
                new StringReader("{\"animations\":{\"test\":{\"animation_length\":2,\"bones\":{\"b4\":{\"scale\":0}}}}}"),
                "test").emotes().getFirst();
        EmotePlayer pHidden = new EmotePlayer(hiddenAncestor);
        pHidden.seek(0.5);
        assertFalse(geo.visible(leaf, pHidden, 0));
        assertTrue(geo.visible(geo.boneByName("b3"), pHidden, 0));

        // Hidden when player-bone root right_arm is scaled to 0
        Emote hiddenPlayerBone = new EmoteParser().parse(
                new StringReader("{\"animations\":{\"test\":{\"animation_length\":2,\"bones\":{\"right_arm\":{\"scale\":0}}}}}"),
                "test").emotes().getFirst();
        EmotePlayer pHiddenRoot = new EmotePlayer(hiddenPlayerBone);
        pHiddenRoot.seek(0.5);
        assertFalse(geo.visible(leaf, pHiddenRoot, 0));
    }
}
