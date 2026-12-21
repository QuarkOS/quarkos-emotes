package dev.quarkos.emotes.animation;

import java.util.*;
/** One instance per entity; time advances at 20 Hz and render sampling adds partial ticks. */
public final class EmotePlayer {
    public static final double BLEND_SECONDS=.15;
    public static final double BLEND_OUT_SECONDS=.2;
    public static final int MAX_SOUNDS_PER_TICK=32;
    public enum State { PLAYING, HOLDING, BLENDING_OUT, DONE }
    private final Emote emote;
    private double elapsed, stopTime=Double.NaN, frozen=Double.NaN, previous=-1e-9;
    private double elapsedBase;
    private long elapsedTicks;
    public EmotePlayer(Emote emote) { this.emote=emote; }
    /** Resume tracking without replaying old sounds or freezing the animation. */
    public void seek(double seconds) {
        if(!Double.isFinite(seconds)||seconds<0)throw new IllegalArgumentException("Invalid elapsed time");
        elapsed=elapsedBase=seconds;elapsedTicks=0;previous=seconds;frozen=Double.NaN;stopTime=Double.NaN;
        if(elapsed>=emote.totalLength()) { frozen=emote.totalLength();stopTime=emote.totalLength(); }
    }
    /** Resource reload replaces definitions without replaying already emitted sound events. */
    public EmotePlayer rebind(Emote definition) {
        var next=new EmotePlayer(definition);next.seek(elapsed);return next;
    }
    public Emote emote() { return emote; }
    public void freeze(double seconds) { frozen=seconds; elapsed=elapsedBase=Math.max(BLEND_SECONDS,seconds);elapsedTicks=0; }
    public void stop() { if(Double.isNaN(stopTime)) { frozen=timeline(0); stopTime=elapsed; } }
    public boolean stopping() { return !Double.isNaN(stopTime); }
    public void tick() {
        // Count ticks from an anchor rather than accumulating .05 rounding
        // error, which would select the pre value at e.g. tick 44 (2.20 s).
        elapsedTicks++;elapsed=clock(0);
        if(Double.isNaN(frozen)&&elapsed>=emote.totalLength()) {
            frozen=emote.totalLength(); stopTime=emote.totalLength();
        }
    }
    public State state() {
        if(finished()) return State.DONE;
        if(stopping()) return State.BLENDING_OUT;
        return segment(0).animation().loop()==Emote.Loop.HOLD && time(0)>=emote.length() ? State.HOLDING : State.PLAYING;
    }
    public boolean finished() { return stopping() && elapsed-stopTime>=BLEND_OUT_SECONDS-1e-9; }
    /** Props disappear immediately on stop; only the player pose blends back to vanilla. */
    public boolean propsVisible(double partialTicks) { return clock(partialTicks)<endTime() && weight(partialTicks)>0; }
    // Add in tick units before dividing: 43 ticks + partial=1 must be
    // exactly the same sample as tick 44, including after seek/rebind.
    private double clock(double partialTicks) { return (elapsedBase*20+elapsedTicks+partialTicks)/20; }
    private double timeline(double partialTicks) { return Double.isNaN(frozen)?clock(partialTicks):frozen; }
    public Emote.Segment segment(double partialTicks) { return emote.segment(timeline(partialTicks)); }
    public double time(double partialTicks) { return segment(partialTicks).time(); }
    public double weight(double partialTicks) {
        double now=clock(partialTicks),end=endTime();
        if(now-end>=BLEND_OUT_SECONDS-1e-9)return 0;
        // Cancel during entry from the current weight; entry must not keep
        // increasing while the pose is already fading out.
        return Math.min(1,Math.min(now,end)/BLEND_SECONDS)*Math.max(0,Math.min(1,1-(now-end)/BLEND_OUT_SECONDS));
    }
    private double endTime() {
        if(stopping()) return stopTime;
        return Double.isNaN(frozen) ? emote.totalLength() : Double.POSITIVE_INFINITY;
    }
    public Map<String,Emote.Pose> pose(double partialTicks) {
        Map<String,Emote.Pose> pose=new LinkedHashMap<>(); var segment=segment(partialTicks);var clip=segment.animation();
        clip.bones().forEach((name,bone)->pose.put(name,bone.sample(segment.time(),clip.easing(),clip.loop()==Emote.Loop.LOOP))); return pose;
    }
    public List<Emote.Sound> sounds() {
        double now=Double.isNaN(frozen)?elapsed:frozen;
        List<Emote.Sound> due=new ArrayList<>();
        if(!stopping() && Double.isNaN(frozen)) {
            if(emote.enter()!=null) collectSounds(emote.enter(),0,false,now,due);
            collectSounds(emote,emote.entryLength(),emote.loop()==Emote.Loop.LOOP,now,due);
            if(emote.followLoop()!=null) collectSounds(emote.followLoop(),emote.entryLength()+emote.length(),true,now,due);
        }
        previous=now; return due;
    }
    private void collectSounds(Emote clip,double start,boolean repeat,double now,List<Emote.Sound> due) {
        if(due.size()>=MAX_SOUNDS_PER_TICK)return;
        if(!Double.isFinite(clip.length())||clip.length()<EmoteParser.MIN_LENGTH)return;
        if(!Double.isFinite(start)||!Double.isFinite(now))return;
        // Tick sums may land a few ULPs below an authored timestamp. Use the
        // same tolerance for both bounds so a boundary cue fires once on time.
        double limit=now+1e-9,after=previous<0?previous:previous+1e-9;
        if(limit<start)return;
        for(var sound:clip.sounds()) {
            if(due.size()>=MAX_SOUNDS_PER_TICK)return;
            if(!Double.isFinite(sound.time()))continue;
            long first=0,last=0;
            if(repeat) {
                double firstD=Math.floor((after-start-sound.time())/clip.length())+1;
                double lastD=Math.floor((limit-start-sound.time())/clip.length());
                if(!Double.isFinite(firstD)||!Double.isFinite(lastD))continue;
                if(firstD>=Long.MAX_VALUE||lastD<0)continue;
                first=firstD<=0?0L:(long)firstD;
                last=lastD>=Long.MAX_VALUE?Long.MAX_VALUE:(long)lastD;
                if(first>last)continue;
            }
            int iterations=0;
            for(long c=first;c<=last && due.size()<MAX_SOUNDS_PER_TICK && iterations<MAX_SOUNDS_PER_TICK+2;c++) {
                iterations++;
                double at=start+c*clip.length()+sound.time();
                if(at>after && at<=limit)due.add(sound);
                if(c==Long.MAX_VALUE)break;
            }
        }
    }

}
