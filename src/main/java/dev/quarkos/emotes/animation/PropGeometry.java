package dev.quarkos.emotes.animation;

import com.google.gson.*;
import java.io.Reader;
import java.util.*;

/** Bedrock box-UV geometry; names are preserved exactly for animation binding. */
public final class PropGeometry {
    public static final int MAX_GEOMETRIES = 64;
    public static final int MAX_BONES = 256;
    public static final int MAX_CUBES = 1024;
    public static final int MAX_PARENT_DEPTH = 32;

    public record Cube(Vec3 origin,Vec3 size,int u,int v,Vec3 pivot,Vec3 rotation,boolean mirror,double inflate) {}
    public record Bone(String name,String parent,Vec3 pivot,Vec3 rotation,List<Cube> cubes) {
        public Bone { cubes=List.copyOf(cubes); }
        public Emote.Pose sample(EmotePlayer player,double partial) {
            return player.pose(partial).getOrDefault(name,new Emote.Pose(Vec3.ZERO,Vec3.ZERO,Vec3.ONE));
        }
    }

    private final String texture;
    private final int textureWidth;
    private final int textureHeight;
    private final List<Bone> bones;
    private final Map<String,Bone> bonesByName;

    public PropGeometry(String texture,int textureWidth,int textureHeight,List<Bone> bones) {
        this(texture,textureWidth,textureHeight,List.copyOf(bones),indexBones(bones));
    }

    private PropGeometry(String texture,int textureWidth,int textureHeight,List<Bone> bones,Map<String,Bone> bonesByName) {
        this.texture=texture;
        this.textureWidth=textureWidth;
        this.textureHeight=textureHeight;
        this.bones=bones;
        this.bonesByName=bonesByName;
    }

    private static Map<String,Bone> indexBones(List<Bone> bones) {
        Map<String,Bone> byName=new HashMap<>(Math.max(16,bones.size()*2));
        for(var bone:bones) {
            if(byName.putIfAbsent(bone.name(),bone)!=null)throw new IllegalArgumentException("Duplicate geometry bone "+bone.name());
        }
        return Map.copyOf(byName);
    }

    public String texture() { return texture; }
    public int textureWidth() { return textureWidth; }
    public int textureHeight() { return textureHeight; }
    public List<Bone> bones() { return bones; }
    public Bone boneByName(String name) { return bonesByName.get(name); }

    @Override public boolean equals(Object obj) {
        if(this==obj)return true;
        if(!(obj instanceof PropGeometry other))return false;
        return textureWidth==other.textureWidth&&textureHeight==other.textureHeight
                &&Objects.equals(texture,other.texture)&&Objects.equals(bones,other.bones);
    }
    @Override public int hashCode() { return Objects.hash(texture,textureWidth,textureHeight,bones); }
    @Override public String toString() {
        return "PropGeometry[texture="+texture+", textureWidth="+textureWidth+", textureHeight="+textureHeight+", bones="+bones+"]";
    }

    /** Signed scales may mirror; a near-zero magnitude on any axis hides. */
    public static boolean hidden(Vec3 scale) {
        return Math.abs(scale.x())<1e-4||Math.abs(scale.y())<1e-4||Math.abs(scale.z())<1e-4;
    }
    /** Shared by rendering and proof checks; an invisible ancestor hides its descendants. */
    public boolean visible(Bone bone,EmotePlayer player,double partial) {
        if(!player.propsVisible(partial))return false;
        Map<String,Emote.Pose> pose=player.pose(partial);
        Bone cursor=bone;
        for(int depth=0;cursor!=null;depth++) {
            if(depth>MAX_PARENT_DEPTH)throw new IllegalArgumentException("Geometry parent depth exceeds "+MAX_PARENT_DEPTH);
            Emote.Pose sampled=pose.get(cursor.name());
            if(sampled!=null&&hidden(sampled.scale()))return false;
            String parent=cursor.parent();
            if(parent==null)return true;
            if(PropTransform.PLAYER_BONES.contains(parent)) {
                if(depth+1>MAX_PARENT_DEPTH)throw new IllegalArgumentException("Geometry parent depth exceeds "+MAX_PARENT_DEPTH);
                var track=player.segment(partial).animation().bones().get(parent);
                // Player limbs are never implicitly hidden by prop visibility.
                return track==null||track.scale().keys().isEmpty()||!hidden(pose.get(parent).scale());
            }
            cursor=boneByName(parent);
            if(cursor==null)throw new NoSuchElementException("Missing geometry parent "+parent);
        }
        return true;
    }
    public static List<PropGeometry> parse(Reader reader,String texture) {
        JsonObject root=JsonParser.parseReader(reader).getAsJsonObject();
        if(!"1.12.0".equals(root.get("format_version").getAsString())) throw new IllegalArgumentException("Expected geometry format_version 1.12.0");
        JsonArray geometries=root.getAsJsonArray("minecraft:geometry");
        if(geometries.size()>MAX_GEOMETRIES)throw new IllegalArgumentException("Too many geometries (max "+MAX_GEOMETRIES+")");
        List<PropGeometry> result=new ArrayList<>(geometries.size());
        for(var entry:geometries) {
            var geo=entry.getAsJsonObject(); var description=geo.getAsJsonObject("description");
            int width=description.get("texture_width").getAsInt(),height=description.get("texture_height").getAsInt();
            if(width<=0||height<=0)throw new IllegalArgumentException("Invalid texture dimensions");
            JsonArray boneArray=geo.getAsJsonArray("bones");
            if(boneArray.size()>MAX_BONES)throw new IllegalArgumentException("Too many geometry bones (max "+MAX_BONES+")");
            List<Bone> bones=new ArrayList<>(boneArray.size());
            Map<String,Bone> byName=new HashMap<>(Math.max(16,boneArray.size()*2));
            int totalCubes=0;
            for(var value:boneArray) {
                var b=value.getAsJsonObject();String name=b.get("name").getAsString();
                if(byName.containsKey(name))throw new IllegalArgumentException("Duplicate geometry bone "+name);
                List<Cube> cubes=new ArrayList<>();
                if(b.has("cubes")) {
                    JsonArray cubeArray=b.getAsJsonArray("cubes");
                    totalCubes+=cubeArray.size();
                    if(totalCubes>MAX_CUBES)throw new IllegalArgumentException("Too many geometry cubes (max "+MAX_CUBES+")");
                    for(var item:cubeArray) {
                        var c=item.getAsJsonObject();var uv=c.getAsJsonArray("uv");
                        if(uv.size()!=2)throw new IllegalArgumentException("Expected box UV [u,v]");
                        Vec3 size=vec(c,"size",Vec3.ZERO);
                        if(size.x()<0||size.y()<0||size.z()<0)throw new IllegalArgumentException("Negative cube size");
                        double inflate=c.has("inflate")?c.get("inflate").getAsDouble():0;
                        if(!Double.isFinite(inflate))throw new IllegalArgumentException("Non-finite inflate");
                        cubes.add(new Cube(vec(c,"origin",Vec3.ZERO),size,uv.get(0).getAsInt(),uv.get(1).getAsInt(),
                                vec(c,"pivot",Vec3.ZERO),vec(c,"rotation",Vec3.ZERO),bool(c,"mirror",bool(b,"mirror",false)),
                                inflate));
                    }
                }
                String parent=b.has("parent")&&!b.get("parent").isJsonNull()?b.get("parent").getAsString():null;
                Bone bone=new Bone(name,parent,vec(b,"pivot",Vec3.ZERO),vec(b,"rotation",Vec3.ZERO),cubes);
                bones.add(bone);
                byName.put(name,bone);
            }
            validateParents(bones,byName);
            result.add(new PropGeometry(texture,width,height,List.copyOf(bones),Map.copyOf(byName)));
        }
        return List.copyOf(result);
    }
    private static void validateParents(List<Bone> bones,Map<String,Bone> byName) {
        // Three-state iterative traversal: 0 = unvisited, 1 = visiting, 2 = verified.
        Map<String,Integer> state=new HashMap<>(Math.max(16,bones.size()*2));
        Map<String,Integer> depth=new HashMap<>(Math.max(16,bones.size()*2));
        List<Bone> chain=new ArrayList<>();
        for(var start:bones) {
            if(state.getOrDefault(start.name(),0)==2)continue;
            chain.clear();
            Bone cursor=start;
            int baseDepth=0;
            while(cursor!=null) {
                int st=state.getOrDefault(cursor.name(),0);
                if(st==1)throw new IllegalArgumentException("Geometry parent cycle");
                if(st==2) { baseDepth=depth.get(cursor.name())+1; break; }
                state.put(cursor.name(),1);
                chain.add(cursor);
                String parent=cursor.parent();
                if(parent==null) { baseDepth=0; break; }
                if(PropTransform.PLAYER_BONES.contains(parent)) { baseDepth=1; break; }
                Bone next=byName.get(parent);
                if(next==null)throw new IllegalArgumentException("Missing geometry parent "+parent);
                cursor=next;
            }
            for(int i=chain.size()-1,d=baseDepth;i>=0;i--,d++) {
                if(d>MAX_PARENT_DEPTH)throw new IllegalArgumentException("Geometry parent depth exceeds "+MAX_PARENT_DEPTH);
                String name=chain.get(i).name();
                depth.put(name,d);
                state.put(name,2);
            }
        }
    }
    private static boolean bool(JsonObject o,String key,boolean fallback) { return o.has(key)?o.get(key).getAsBoolean():fallback; }
    private static Vec3 vec(JsonObject o,String key,Vec3 fallback) {
        if(!o.has(key))return fallback;
        var a=o.getAsJsonArray(key);if(a.size()!=3)throw new IllegalArgumentException("Expected vec3 "+key);
        var v=new Vec3(a.get(0).getAsDouble(),a.get(1).getAsDouble(),a.get(2).getAsDouble());
        if(!Double.isFinite(v.x()+v.y()+v.z()))throw new IllegalArgumentException("Non-finite "+key);
        return v;
    }
}
