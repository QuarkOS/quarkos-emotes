package dev.quarkos.emotes.network;
import java.util.*;
import java.util.regex.Pattern;
/** Server accepts only bounded ids; no animation data or paths ever cross the wire. */
public final class ProtocolGuard {
    public static final int MAX_ID_LENGTH=128;
    private static final Pattern ID_PATTERN=Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final class Timing { Long play, stop; }
    private final Map<Object,Timing> last=new WeakHashMap<>();
    public static boolean validId(String id) {
        return id!=null&&id.length()<=MAX_ID_LENGTH&&(id.isEmpty()||ID_PATTERN.matcher(id).matches());
    }
    public synchronized void remove(Object player) { last.remove(player); }
    public synchronized boolean accept(Object player,String id,long now) {
        if(!validId(id)) return false;
        Timing timing=last.computeIfAbsent(player,key->new Timing());
        Long previous=id.isEmpty()?timing.stop:timing.play;
        long interval=id.isEmpty()?50_000_000L:200_000_000L;
        if(previous!=null&&now-previous<interval) return false;
        // A stop immediately after play must be accepted; separate clocks still bound stop spam.
        if(id.isEmpty()) timing.stop=now;else timing.play=now;
        return true;
    }
}
