package rip.ysm.client26;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/** An optional animation cache bound to the same source as the render cache. */
final class AnimationSet {
    record Scalar(float base, int program) {
        float value(Molang vm) { return program == 0 ? base : vm.eval(program, base); }
    }
    record Key(float seconds, int easing, Scalar[] before, Scalar[] after) {}
    record Track(int joint, Key[] rotation, Key[] position, Key[] scale) {}
    record Event(float seconds, int[] programs) {}
    record Clip(String name, float length, int loop, Scalar weight, Track[] tracks, Event[] events) {
        boolean usable() { return tracks.length != 0 || events.length != 0; }
        boolean ended(float time) { return loop != 1 && length > 0 && time >= length; }
        float local(float time) {
            if (length <= 0) return time;
            return loop == 1 ? time % length : Math.min(length, time);
        }
    }
    record Ref(String name, int condition) {}
    record State(String name, float blend, Ref[] animations, Ref[] transitions, int[] enter, int[] exit) {}
    record Controller(String name, State initial, Map<String, State> states) {}
    record Form(String type, String title, int read, float step, float min, float max, Ref[] choices, int write) {}

    final Map<String, Clip> main = new LinkedHashMap<>(), extra = new LinkedHashMap<>(), arm = new LinkedHashMap<>(),
            fpArm = new LinkedHashMap<>();
    final Map<String, String> menu = new LinkedHashMap<>();
    final Map<String, Controller> controllers = new TreeMap<>();
    final Map<String, Form> forms = new LinkedHashMap<>();
    final int[] init;
    final List<String> textures = new ArrayList<>();
    final Molang vm;
    final CompiledModel.Profile profile;
    private final Map<String, Integer> indices = new HashMap<>(), armIndices = new HashMap<>();
    private int remaining = 1_500_000;
    private int nameBudget = 8 << 20;

    static AnimationSet read(Path file, String key, List<ModelPack.Joint> joints, CompiledModel.Profile profile) throws IOException {
        return read(file, key, joints, List.of(), profile);
    }

    static AnimationSet read(Path file, String key, List<ModelPack.Joint> joints, List<ModelPack.Joint> armJoints,
                             CompiledModel.Profile profile) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 64L << 20)
            throw new IOException("无效的动画缓存");
        try (var raw = Files.newInputStream(file);
             var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw, 65536)))) {
            int magic = in.readInt();
            if ((magic != 0x4f594101 && magic != 0x4f594102) || !key.equals(in.readUTF()))
                throw new IOException("动画缓存与模型不匹配");
            AnimationSet set = new AnimationSet(in, joints, armJoints, profile);
            if (in.read() != -1) throw new IOException("Unexpected data in animation cache");
            return set;
        }
    }

    private AnimationSet(DataInputStream in, List<ModelPack.Joint> joints, List<ModelPack.Joint> armJoints,
                         CompiledModel.Profile profile) throws IOException {
        this.profile = profile;
        for (int i = 0; i < joints.size(); i++) indices.put(joints.get(i).bone().name, i);
        if (armJoints.isEmpty()) armIndices.putAll(indices);
        else for (int i = 0; i < armJoints.size(); i++) armIndices.put(armJoints.get(i).bone().name, i);
        for (int n = count(in, 4096); n > 0; n--) {
            String file = name(in), id = name(in);
            boolean isFpArm = file.equals("fp_arm") || file.equals("fp.arm");
            Map<String, Integer> targetIndices = isFpArm ? armIndices : indices;
            float duration = in.readFloat();
            if (!Float.isFinite(duration) || duration < 0) duration = 0;
            int loop = in.readInt();
            Scalar weight = scalar(in);
            Track[] tracks = new Track[count(in, 100_000)];
            for (int i = 0; i < tracks.length; i++) {
                int index = targetIndices.getOrDefault(name(in), -1);
                tracks[i] = new Track(index, keys(in), keys(in), keys(in));
            }
            Event[] events = new Event[count(in, 100_000)];
            for (int i = 0; i < events.length; i++) events[i] = new Event(number(in), programs(in));
            Arrays.sort(events, Comparator.comparingDouble(Event::seconds));
            var map = switch (file) {
                case "main" -> main;
                case "extra" -> extra;
                case "arm" -> arm;
                case "fp_arm", "fp.arm" -> fpArm;
                default -> throw new IOException("未知的动画组");
            };
            map.put(id, new Clip(id, duration, loop, weight, tracks, events));
        }
        for (int n = count(in, 1024); n > 0; n--) {
            name(in); // Controllers are keyed by player slot, independent of the author's filename.
            String id = name(in), initial = name(in);
            Map<String, State> states = new LinkedHashMap<>();
            for (int j = count(in, 32768); j > 0; j--) {
                String state = name(in);
                states.put(state, new State(state, number(in), refs(in), refs(in), programs(in), programs(in)));
            }
            if (!states.isEmpty()) controllers.put(id, new Controller(id, states.getOrDefault(initial,
                    states.values().iterator().next()), states));
        }
        for (int n = count(in, 4096); n > 0; n--) {
            String id = name(in), title = name(in);
            if (extra.containsKey(id) && extra.get(id).usable()) menu.put(id, title.isBlank() ? id : title);
        }
        for (var clip : extra.values()) if (clip.usable() && !clip.name.startsWith("ctrl:"))
            menu.putIfAbsent(clip.name, clip.name);
        for (int n = count(in, 65536); n > 0; n--) { name(in); in.readInt(); }
        for (int g = count(in, 4096); g > 0; g--) {
            name(in);
            String group = name(in);
            for (int n = count(in, 4096); n > 0; n--) {
                String type = name(in), title = name(in);
                name(in);
                String id = "cfg" + (forms.size() + 1);
                forms.put(id, new Form(type, title, in.readInt(), number(in), number(in), number(in), refs(in), in.readInt()));
                menu.put(id, group + " · " + title);
            }
        }
        init = programs(in);
        for (int i = count(in, 64); i > 0; i--) textures.add(name(in));
        vm = Molang.read(in);
    }

    private int count(DataInputStream in, int max) throws IOException {
        int size = in.readInt();
        if (size < 0 || size > max || (remaining -= size) < 0) throw new IOException("Animation data exceeds limit");
        return size;
    }

    private String name(DataInputStream in) throws IOException {
        String value = in.readUTF();
        if ((nameBudget -= value.length()) < 0) throw new IOException("Animation string limit");
        return value;
    }

    private static float number(DataInputStream in) throws IOException {
        float value = in.readFloat();
        if (!Float.isFinite(value)) throw new IOException("Invalid animation value");
        return value;
    }

    private static Scalar scalar(DataInputStream in) throws IOException {
        return new Scalar(number(in), in.readInt());
    }

    private static Scalar[] vector(DataInputStream in) throws IOException {
        return new Scalar[]{scalar(in), scalar(in), scalar(in)};
    }

    private Key[] keys(DataInputStream in) throws IOException {
        Key[] keys = new Key[count(in, 1_000_000)];
        for (int i = 0; i < keys.length; i++) {
            float seconds = number(in);
            int easing = in.readInt();
            boolean post = in.readBoolean();
            Scalar[] before = vector(in);
            keys[i] = new Key(seconds, easing, before, post ? vector(in) : before);
        }
        Arrays.sort(keys, Comparator.comparingDouble(Key::seconds));
        return keys;
    }

    private int[] programs(DataInputStream in) throws IOException {
        int[] ids = new int[count(in, 65536)];
        for (int i = 0; i < ids.length; i++) ids[i] = in.readInt();
        return ids;
    }

    private Ref[] refs(DataInputStream in) throws IOException {
        Ref[] refs = new Ref[count(in, 65536)];
        for (int i = 0; i < refs.length; i++) refs[i] = new Ref(name(in), in.readInt());
        return refs;
    }
}
