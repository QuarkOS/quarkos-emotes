package dev.quarkos.emotes;

import com.mojang.blaze3d.platform.InputConstants;
import dev.quarkos.emotes.animation.*;
import dev.quarkos.emotes.config.*;
import dev.quarkos.emotes.config.ui.EmotePreview;
import dev.quarkos.emotes.network.PlaybackState;
import dev.quarkos.emotes.network.ProtocolGuard;
import dev.quarkos.emotes.network.RemoteApply;
import net.minecraft.client.*;
import net.minecraft.client.resources.sounds.*;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.*;
import net.minecraft.util.RandomSource;
import java.util.*;
//? if <26.3 {
import org.lwjgl.glfw.GLFW;
//?}
public final class EmotesClient {
    public static final String MOD_ID="quarkos_emotes";
    //? if >=1.21.11 {
    private static final KeyMapping.Category CATEGORY=KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID,"emotes"));
    //?} else {
    /*private static final String CATEGORY="key.categories.quarkos_emotes";
    *///?}
    public static final KeyMapping OPEN=new KeyMapping("key.quarkos_emotes.open",InputConstants.Type.KEYSYM,GLFW.GLFW_KEY_B,CATEGORY);
    public static final KeyMapping[] FAVORITES=java.util.stream.IntStream.range(1,5).mapToObj(i->
            new KeyMapping("key.quarkos_emotes.favorite_"+i,InputConstants.Type.KEYSYM,GLFW.GLFW_KEY_UNKNOWN,CATEGORY)).toArray(KeyMapping[]::new);
    public static final KeyMapping[] QUICK_SLOTS=java.util.stream.IntStream.rangeClosed(1,EmoteConfig.SLOT_COUNT).mapToObj(i->
            new KeyMapping("key.quarkos_emotes.slot_"+i,InputConstants.Type.KEYSYM,GLFW.GLFW_KEY_UNKNOWN,CATEGORY)).toArray(KeyMapping[]::new);
    private static final Map<UUID,EmotePlayer> PLAYERS=new LinkedHashMap<>();
    private static final Map<UUID,Object> ENTITIES=new LinkedHashMap<>();
    private record RemoteCue(String id,int elapsed,long queuedTick) {}
    /** Cues that arrived before the client world existed, plus unknown ids waiting on a reload. */
    private static final Map<UUID,RemoteCue> PENDING=new LinkedHashMap<>();
    private static final Map<UUID,Integer> REMOTE_ELAPSED=new LinkedHashMap<>();
    private static final Map<UUID,Integer> MISSING=new LinkedHashMap<>();
    private static long clientTick;
    public static int remoteElapsed(UUID id) { return REMOTE_ELAPSED.getOrDefault(id,-1); }
    private static boolean ready,hinted;
    private static Object level,localEntity,connection;
    private static boolean sharedLocal;
    private static int hintCount;
    private static java.util.function.BooleanSupplier capability=()->false;
    public static void capability(java.util.function.BooleanSupplier c) { capability=c; }
    public static boolean canSend() { return capability.getAsBoolean(); }
    public static int hintCount() { return hintCount; }
    private static CameraType savedCamera;
    private static net.minecraft.world.phys.Vec3 lastPosition;
    private static java.util.function.Function<String,Boolean> sender=id->false;
    public static String selected="";
    public static void sender(java.util.function.Function<String,Boolean> s) { sender=s; }
    public static EmotePlayer player(UUID id) { return PLAYERS.get(id); }
    public static EmotePlayer entity(int id) {
        var preview=EmotePreview.playback(id);
        if(preview!=null)return preview;
        Minecraft mc=Minecraft.getInstance();
        if(mc.level==null) return null;
        var entity=mc.level.getEntity(id);
        if(entity==null || (!EmoteConfig.get().showOthers&&entity!=mc.player)) return null;
        if(entity==mc.player&&mc.options.getCameraType().isFirstPerson()&&EmoteConfig.get().firstPerson==EmoteConfig.FirstPerson.NONE) return null;
        return PLAYERS.get(entity.getUUID());
    }
    private static boolean isTrackedPlayer(Minecraft mc,UUID uuid) {
        var conn=mc.getConnection();
        boolean hasConnection=conn!=null;
        boolean inOnlineList=hasConnection&&conn.getPlayerInfo(uuid)!=null;
        boolean inLevel=mc.level!=null&&mc.level.getPlayerByUUID(uuid)!=null;
        return RemoteApply.acceptRemotePlayer(hasConnection,inOnlineList,inLevel);
    }
    private static void putPlayer(Minecraft mc,UUID uuid,EmotePlayer playback) {
        UUID localId=mc.player==null?null:mc.player.getUUID();
        UUID evicted=RemoteApply.putBounded(PLAYERS,uuid,playback,RemoteApply.MAX_TRACKED_PLAYERS,localId);
        if(evicted!=null) { ENTITIES.remove(evicted); MISSING.remove(evicted); REMOTE_ELAPSED.remove(evicted); }
    }
    private static void queuePending(UUID uuid,String id,int elapsed) {
        UUID evicted=RemoteApply.putBounded(PENDING,uuid,new RemoteCue(id,elapsed,clientTick),RemoteApply.MAX_TRACKED_PLAYERS);
        if(evicted!=null&&!PLAYERS.containsKey(evicted)) REMOTE_ELAPSED.remove(evicted);
    }
    public static void receive(UUID uuid,String id) { receive(uuid,id,0); }
    public static void receive(UUID uuid,String id,int elapsed) {
        Minecraft mc=Minecraft.getInstance();
        if(!mc.isSameThread()) { mc.execute(()->receive(uuid,id,elapsed));return; }
        if(uuid==null||!ProtocolGuard.validId(id)||!PlaybackState.validElapsed(elapsed))return;
        // Local playback starts immediately and must not restart on the server echo.
        if(mc.player!=null&&mc.player.getUUID().equals(uuid))return;
        if(!isTrackedPlayer(mc,uuid)) {
            if(id.isEmpty()&&(PLAYERS.containsKey(uuid)||PENDING.containsKey(uuid)||REMOTE_ELAPSED.containsKey(uuid))) {
                var p=PLAYERS.get(uuid);if(p!=null)p.stop();
                PENDING.remove(uuid);REMOTE_ELAPSED.remove(uuid);
            }
            return;
        }
        if(mc.level==null) {
            if(id.isEmpty()) { PENDING.remove(uuid);REMOTE_ELAPSED.remove(uuid);return; }
            queuePending(uuid,id,elapsed);
            return;
        }
        applyCue(mc,uuid,id,elapsed);
    }
    private static void applyCue(Minecraft mc,UUID uuid,String id,int elapsed) {
        if(id.isEmpty()) { var p=PLAYERS.get(uuid);if(p!=null)p.stop();PENDING.remove(uuid);REMOTE_ELAPSED.remove(uuid);return; }
        var emote=EmoteResources.REGISTRY.get(id);
        if(emote==null) { queuePending(uuid,id,elapsed);return; }
        var playback=new EmotePlayer(emote);playback.seek(elapsed/1000.0);
        putPlayer(mc,uuid,playback);
        var entity=mc.level.getPlayerByUUID(uuid);
        if(entity!=null) RemoteApply.putBounded(ENTITIES,uuid,entity,RemoteApply.MAX_TRACKED_PLAYERS);
        else ENTITIES.remove(uuid);
        RemoteApply.putBounded(REMOTE_ELAPSED,uuid,elapsed,RemoteApply.MAX_TRACKED_PLAYERS);
        MISSING.remove(uuid);PENDING.remove(uuid);
        org.slf4j.LoggerFactory.getLogger("quarkos_emotes").debug("EMOTE_REMOTE apply id={} elapsedMs={} phase={}",id,elapsed,playback.time(0));
    }
    public static void play(String id) {
        Minecraft mc=Minecraft.getInstance();synchronizeWorld(mc);if(mc.player==null)return;
        var emote=EmoteResources.REGISTRY.get(id); if(emote==null) return;
        selected=id; putPlayer(mc,mc.player.getUUID(),new EmotePlayer(emote));
        if(savedCamera==null&&EmoteConfig.get().firstPerson==EmoteConfig.FirstPerson.THIRD_PERSON_CAMERA&&mc.options.getCameraType().isFirstPerson()) {
            savedCamera=mc.options.getCameraType(); mc.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }
        lastPosition=mc.player.position();
        boolean shared=sender.apply(id);sharedLocal=shared;
        if(!shared&&!mc.hasSingleplayerServer()&&!hinted) {
            hinted=true;
            hintCount++;
            //? if >=26.1 {
            /*mc.player.sendSystemMessage(Component.translatable("text.quarkos_emotes.local_only"));
            *///?} else {
            mc.player.displayClientMessage(Component.translatable("text.quarkos_emotes.local_only"),false);
            //?}
        }
    }
    public static void preview(String id) {
        Minecraft mc=Minecraft.getInstance();synchronizeWorld(mc);var emote=EmoteResources.REGISTRY.get(id);
        if(mc.player!=null&&emote!=null) {
            if(sharedLocal) {sender.apply("");sharedLocal=false;}
            restoreCamera(mc);putPlayer(mc,mc.player.getUUID(),new EmotePlayer(emote));
        }
    }
    public static void stop() {
        Minecraft mc=Minecraft.getInstance(); if(mc.player==null) return;
        var p=PLAYERS.get(mc.player.getUUID());if(p!=null)p.stop();
        if(sharedLocal) {sender.apply("");sharedLocal=false;}
    }
    public static void reload() {
        Minecraft mc=Minecraft.getInstance();
        if(!mc.isSameThread()) {mc.execute(EmotesClient::reload);return;}
        stop();
        if(mc.player!=null) {var id=mc.player.getUUID();PLAYERS.remove(id);ENTITIES.remove(id);MISSING.remove(id);REMOTE_ELAPSED.remove(id);}
        restoreCamera(mc);
    }
    public static void resourcesReloaded() {
        var it=PLAYERS.entrySet().iterator();
        while(it.hasNext()) {
            var entry=it.next();var replacement=EmoteResources.REGISTRY.get(entry.getValue().emote().id());
            if(replacement==null||entry.getValue().stopping()) {it.remove();ENTITIES.remove(entry.getKey());MISSING.remove(entry.getKey());REMOTE_ELAPSED.remove(entry.getKey());}
            else entry.setValue(entry.getValue().rebind(replacement));
        }
        Minecraft mc=Minecraft.getInstance();
        if(mc!=null&&mc.level!=null) flushPending(mc);
    }
    private static void restoreCamera(Minecraft mc) { if(savedCamera!=null) { mc.options.setCameraType(savedCamera); savedCamera=null; } }
    private static void synchronizeWorld(Minecraft mc) {
        boolean sameConnection=connection==mc.getConnection();
        if(!sameConnection) {
            // Keep a cue that raced ahead of the first connection. A later session starts clean.
            if(!RemoteApply.retainCueOnConnectionChange(connection!=null)) {PENDING.clear();REMOTE_ELAPSED.clear();}
            connection=mc.getConnection();hinted=false;hintCount=0;
        }
        if(level!=mc.level||localEntity!=mc.player) {
            if(sharedLocal&&sameConnection&&mc.getConnection()!=null)sender.apply("");sharedLocal=false;
            // Keep a tracking cue across the first attach and across a local
            // player-object swap. Only a real level change starts a new session.
            boolean drop=RemoteApply.dropRemoteCues(level!=null,level!=mc.level);
            if(drop) {PLAYERS.clear();ENTITIES.clear();MISSING.clear();REMOTE_ELAPSED.clear();}
            else if(localEntity!=null&&localEntity!=mc.player) {
                var id=((net.minecraft.world.entity.player.Player)localEntity).getUUID();
                PLAYERS.remove(id);ENTITIES.remove(id);MISSING.remove(id);REMOTE_ELAPSED.remove(id);
            }
            boolean levelAttached=RemoteApply.shouldFlushPendingOnTick(level!=null,mc.level!=null);
            level=mc.level;localEntity=mc.player;lastPosition=null;
            if(drop) restoreCamera(mc);
            if(levelAttached) flushPending(mc);
        }
    }
    private static void flushPending(Minecraft mc) {
        if(mc.level==null||PENDING.isEmpty())return;
        for(var entry:List.copyOf(PENDING.entrySet())) {
            UUID uuid=entry.getKey();
            RemoteCue cue=entry.getValue();
            if(!isTrackedPlayer(mc,uuid)) {
                PENDING.remove(uuid);
                if(!PLAYERS.containsKey(uuid)) REMOTE_ELAPSED.remove(uuid);
                continue;
            }
            if(cue.id().isEmpty()) { applyCue(mc,uuid,"",cue.elapsed()); continue; }
            if(EmoteResources.REGISTRY.get(cue.id())!=null) applyCue(mc,uuid,cue.id(),cue.elapsed());
        }
    }
    private static void expirePending() {
        if(PENDING.isEmpty()) return;
        var it=PENDING.entrySet().iterator();
        while(it.hasNext()) {
            var entry=it.next();
            long age=clientTick-entry.getValue().queuedTick();
            if(age>Integer.MAX_VALUE||!RemoteApply.keepPendingCue((int)age)) {
                it.remove();
                if(!PLAYERS.containsKey(entry.getKey())) REMOTE_ELAPSED.remove(entry.getKey());
            }
        }
    }
    public static void tick(Minecraft mc) {
        clientTick++;
        if(!ready) { ready=true; EmoteConfig.load(mc.gameDirectory.toPath()); }
        synchronizeWorld(mc);
        expirePending();
        if(mc.screen!=null&&!ClientProofHooks.visual()) {stop();restoreCamera(mc);}
        if(mc.player!=null&&!mc.player.isAlive())restoreCamera(mc);
        if(mc.player!=null) {
            boolean activated=false;
            while(OPEN.consumeClick()) {
                if(mc.screen==null&&!activated) {stop();mc.setScreen(new EmoteWheelScreen(OPEN.isDown()));activated=true;}
            }
            for(int i=0;i<FAVORITES.length;i++) while(FAVORITES[i].consumeClick()) {
                if(mc.screen==null&&!activated&&i<EmoteConfig.get().favorites.size()) {play(EmoteConfig.get().favorites.get(i));activated=true;}
            }
            for(int i=0;i<QUICK_SLOTS.length;i++) while(QUICK_SLOTS[i].consumeClick()) {
                String id=EmoteConfig.get().slot(i);
                if(mc.screen==null&&!activated&&EmoteResources.REGISTRY.get(id)!=null) {play(id);activated=true;}
            }
            var local=PLAYERS.get(mc.player.getUUID());
            if(local!=null&&!ClientProofHooks.visual()) {
                var o=mc.options;
                boolean moving=o.keyUp.isDown()||o.keyDown.isDown()||o.keyLeft.isDown()||o.keyRight.isDown()
                        ||(lastPosition!=null&&mc.player.position().distanceToSqr(lastPosition)>.0001);
                if((EmoteConfig.get().cancelOnMove&&local.emote().cancelOnMove()&&moving)
                        ||o.keyJump.isDown()||o.keyAttack.isDown()||mc.player.swinging||mc.player.hurtTime>0||!mc.player.isAlive()) stop();
            }
            lastPosition=mc.player.position();
        }
        var it=PLAYERS.entrySet().iterator();
        while(it.hasNext()) {
            var entry=it.next();var p=entry.getValue();
            var entity=mc.level==null?null:mc.level.getPlayerByUUID(entry.getKey());
            if(entity==null) {
                int waited=MISSING.getOrDefault(entry.getKey(),0)+1;
                RemoteApply.putBounded(MISSING,entry.getKey(),waited,RemoteApply.MAX_TRACKED_PLAYERS);
                if(!RemoteApply.keepWhileEntityMissing(waited)) {
                    it.remove();ENTITIES.remove(entry.getKey());MISSING.remove(entry.getKey());REMOTE_ELAPSED.remove(entry.getKey());continue;
                }
                // Keep the phase moving so a late joiner is not stuck at the packet's instant.
                p.tick();p.sounds();
                if(p.finished()) {it.remove();ENTITIES.remove(entry.getKey());MISSING.remove(entry.getKey());REMOTE_ELAPSED.remove(entry.getKey());}
                continue;
            }
            MISSING.remove(entry.getKey());
            Object previous=ENTITIES.get(entry.getKey());
            RemoteApply.putBounded(ENTITIES,entry.getKey(),entity,RemoteApply.MAX_TRACKED_PLAYERS);
            if(RemoteApply.dropOnEntityReplacement(previous!=null,previous==entity,entity.isAlive())) {
                it.remove();ENTITIES.remove(entry.getKey());MISSING.remove(entry.getKey());REMOTE_ELAPSED.remove(entry.getKey());continue;
            }
            p.tick();
            if(mc.player!=null&&entry.getKey().equals(mc.player.getUUID())&&p.stopping()&&sharedLocal) {
                sender.apply("");sharedLocal=false;
            }
            if(EmoteConfig.get().playSounds&&mc.level!=null&&(EmoteConfig.get().showOthers||mc.player!=null&&entry.getKey().equals(mc.player.getUUID()))) {
                for(var s:p.sounds()) if(entity!=null) {
                    Identifier id=Identifier.tryParse(s.id()); if(id!=null) mc.getSoundManager().play(new SimpleSoundInstance(
                            id,SoundSource.PLAYERS,Math.clamp(s.volume()*EmoteConfig.get().soundVolume,0,4),Math.clamp(s.pitch(),.1f,4),
                            RandomSource.create(),false,0,SoundInstance.Attenuation.LINEAR,entity.getX(),entity.getY(),entity.getZ(),false));
                }
            } else p.sounds();
            if(p.finished()) {it.remove();ENTITIES.remove(entry.getKey());MISSING.remove(entry.getKey());REMOTE_ELAPSED.remove(entry.getKey());}
        }
        if(mc.player==null||!PLAYERS.containsKey(mc.player.getUUID())) restoreCamera(mc);
        ClientProofHooks.tick(mc);
    }
}
