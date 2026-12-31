package rip.ysm.client26;

import java.io.*;
import java.util.*;

/** Per-avatar Molang subset. Cache operands are data, never classes or host method names. */
final class Molang {
    private enum Op {
        NUM, STR, UNSET, READ, CALL, MEMBER, INDEX, BLOCK, SET, IF, DEFAULT, LOOP, RETURN, BREAK, CONTINUE,
        POSITIVE, NEGATE, LOGICAL_NOT, AND, OR, LT, LTE, GT, GTE, EQ, NEQ, ADD, SUB, MUL, DIV
    }

    private record Expr(Op op, String name, Object literal, Expr[] children, Object[] arguments) {}
    private static final Expr[] EMPTY = {};
    private final Expr[] programs;
    private final Map<String, Object> values = new HashMap<>(), locals = new HashMap<>();
    private final Map<String, Spring> springs = new HashMap<>();
    private final Map<String, Bone> bones = new HashMap<>(), armBones = new HashMap<>();
    private boolean usingArmBones;

    // The three vector views alias the current pose. No per-frame export of thousands of bones.
    private record Bone(Vector rotation, Vector position, Vector scale) {}
    private record Vector(float[] pose, int offset, float[] rest) {
        Float component(String key) {
            int axis = switch (key) {
                case "x", "0" -> 0;
                case "y", "1" -> 1;
                case "z", "2" -> 2;
                default -> -1;
            };
            if (axis < 0) return null;
            float value = pose[offset + axis];
            if (rest != null) value += (axis == 2 ? 1 : -1) * rest[axis] / Motion.RAD;
            return finite(value);
        }
    }

    void bindBone(String name, float[] pose, float[] rotation) {
        bones.put(name, new Bone(new Vector(pose, 0, rotation), new Vector(pose, 3, null),
                new Vector(pose, 6, null)));
    }

    void bindArmBone(String name, float[] pose, float[] rotation) {
        armBones.put(name, new Bone(new Vector(pose, 0, rotation), new Vector(pose, 3, null),
                new Vector(pose, 6, null)));
    }

    void useArmBones(boolean arm) { usingArmBones = arm; }
    private long frame;
    private final Random random = new Random();
    private int budget, steps;
    private Op flow;
    private Object result;

    private Molang(int count) {
        programs = new Expr[count + 1];
        beginFrame();
    }

    static Molang read(DataInputStream in) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > 65_536) throw new IOException("Molang program count");
        Molang vm = new Molang(count);
        int remaining = 32 << 20;
        int[] nodes = {750_000};
        for (int i = 1; i <= count; i++) {
            int length = in.readInt();
            if (length < 1 || length > (3 << 20) || (remaining -= length) < 0)
                throw new IOException("Molang program size");
            byte[] code = new byte[length];
            in.readFully(code);
            try (var bytes = new DataInputStream(new ByteArrayInputStream(code))) {
                vm.programs[i] = readExpr(bytes, nodes, 0);
                if (bytes.read() != -1) throw new IOException("Trailing expression data");
            }
        }
        return vm;
    }

    private static Expr readExpr(DataInputStream in, int[] nodes, int depth) throws IOException {
        if (depth > 80 || --nodes[0] < 0) throw new IOException("Molang complexity limit");
        Op op;
        try {
            op = Op.valueOf(in.readUTF());
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Unknown Molang operation", invalid);
        }
        Object literal = null;
        String name = "";
        if (op == Op.NUM) literal = finite(in.readFloat());
        if (op == Op.STR || op == Op.READ || op == Op.CALL || op == Op.MEMBER) {
            String text = in.readUTF();
            if (text.length() > 1024) throw new IOException("Molang identifier limit");
            if (op == Op.STR) literal = text;
            else name = op == Op.MEMBER ? text.toLowerCase(Locale.ROOT) : canonical(text);
        }
        int arity = switch (op) {
            case NUM, STR, UNSET, READ, BREAK, CONTINUE -> 0;
            case MEMBER, RETURN, POSITIVE, NEGATE, LOGICAL_NOT -> 1;
            case IF -> 3;
            case BLOCK, CALL -> in.readUnsignedShort();
            default -> 2;
        };
        if (arity > (op == Op.CALL ? 64 : 4096)) throw new IOException("Molang argument limit");
        Expr[] children = arity == 0 ? EMPTY : new Expr[arity];
        for (int i = 0; i < arity; i++) children[i] = readExpr(in, nodes, depth + 1);
        // A program is evaluated serially. Each call site owns its scratch arguments.
        return new Expr(op, name, literal, children, op == Op.CALL && arity > 0 ? new Object[arity] : NO_ARGS);
    }

    private static String canonical(String raw) {
        String name = raw.toLowerCase(Locale.ROOT).replace(':', '.');
        if (name.startsWith("variable.")) name = "v." + name.substring(9);
        if (name.startsWith("v.__ysm_roaming_")) return "r." + name.substring(16);
        if (name.startsWith("__ysm_roaming_")) return "r." + name.substring(14);
        if (name.startsWith("v.roaming.")) return "r." + name.substring(10);
        if (name.startsWith("roaming.")) return "r." + name.substring(8);
        if (name.startsWith("query.")) return "q." + name.substring(6);
        if (name.startsWith("context.")) return "c." + name.substring(8);
        if (name.startsWith("ysm.context.")) return "c." + name.substring(12);
        if (name.startsWith("temp.")) return "t." + name.substring(5);
        if (name.indexOf('.') < 0 && !name.equals("this")) return "v." + name;
        return name;
    }

    void reset() {
        values.clear();
        locals.clear();
        springs.clear();
        beginFrame();
    }

    void beginFrame() {
        frame++;
        budget = 300_000;
    }

    void set(String name, float value) { values.put(canonical(name), finite(value)); }
    void text(String name, String value) { values.put(canonical(name), value); }
    float get(String name) { return number(values.get(canonical(name))); }

    // Sync only model-declared numeric roaming fields and explicit timeline writes. Never
    // serialize the general VM, its world/entity queries, strings, or per-frame scratch data.
    List<String> sharedNames(AnimationSet set) {
        var names = new TreeSet<String>();
        for (var program : programs) collectShared(program, false, names);
        for (var clip : set.extra.values()) {
            for (var event : clip.events()) {
                for (int id : event.programs()) {
                    if (id > 0 && id < programs.length) collectShared(programs[id], true, names);
                }
            }
        }
        return List.copyOf(names);
    }

    private void collectShared(Expr expr, boolean timeline, Set<String> names) {
        if (expr == null) return;
        if (expr.op == Op.READ && expr.name.startsWith("r.")) names.add(expr.name);
        if (timeline && expr.op == Op.SET && expr.children[0].op == Op.READ) {
            String name = expr.children[0].name;
            if (name.startsWith("v.")) names.add(name);
        }
        for (var child : expr.children) collectShared(child, timeline, names);
    }

    Float sharedValue(String name) {
        return values.get(name) instanceof Float value && Float.isFinite(value) && Math.abs(value) <= 10000
                ? value : null;
    }

    float eval(int id, float fallback) {
        return evalInput(id, fallback, Float.NaN);
    }

    /** Menu writes receive one invocation-local input. Ordinary expressions start without it. */
    float evalInput(int id, float fallback, float value) {
        if (id <= 0 || id >= programs.length || budget <= 0) return fallback;
        flow = null;
        result = null;
        steps = Math.min(budget, 16_384);
        if (!locals.isEmpty()) locals.clear();
        if (Float.isFinite(value)) locals.put("t.value", value);
        Object output = run(programs[id]);
        if (flow == Op.RETURN) output = result;
        if (steps < 0 || !(output instanceof Float f) || !Float.isFinite(f)) return fallback;
        return f;
    }

    private static float number(Object v) { return v instanceof Float f ? f : 0; }
    private static boolean truth(Object v) { return v instanceof String s ? !s.isEmpty() : number(v) != 0; }
    private static float bool(boolean value) { return value ? 1f : 0f; }
    private static float finite(double x) { return Float.isFinite((float)x) ? (float)x : 0f; }

    private Object lookup(String name) {
        return (name.startsWith("t.") ? locals : values).get(name);
    }

    private String target(Expr e) {
        if (e.op == Op.READ) return e.name;
        if (e.op != Op.MEMBER && e.op != Op.INDEX) return "";
        String parent = target(e.children[0]);
        if (parent.isEmpty() || parent.length() > 512) return "";
        return parent + "." + (e.op == Op.MEMBER ? e.name : (int)number(run(e.children[1])));
    }

    private Object run(Expr e) {
        if (flow != null || --steps < 0 || --budget < 0) return null;
        Expr[] a = e.children;
        return switch (e.op) {
            case NUM, STR -> e.literal;
            case UNSET -> null;
            case READ -> lookup(e.name);
            case MEMBER, INDEX -> {
                if (a[0].op == Op.CALL || a[0].op == Op.READ) {
                    Object vector = run(a[0]);
                    if (vector instanceof Vector view) {
                        String key = e.op == Op.MEMBER ? e.name : Integer.toString((int)number(run(a[1])));
                        yield view.component(key);
                    }
                    if (a[0].op == Op.READ) yield lookup(target(e));
                    String key = e.op == Op.MEMBER ? e.name : Integer.toString((int)number(run(a[1])));
                    yield vector instanceof String path ? values.get(path + "." + key) : null;
                }
                yield lookup(target(e));
            }
            case SET -> {
                String name = target(a[0]);
                Object value = run(a[1]);
                if (steps >= 0 && flow == null && (name.startsWith("v.") || name.startsWith("r.") || name.startsWith("t."))) {
                    var map = name.startsWith("t.") ? locals : values;
                    if (map.size() < 16_384 || map.containsKey(name)) map.put(name, value);
                }
                yield value;
            }
            case BLOCK -> {
                Object last = null;
                for (Expr item : a) {
                    last = run(item);
                    if (flow != null || steps < 0) break;
                }
                yield last;
            }
            case IF -> run(truth(run(a[0])) ? a[1] : a[2]);
            case DEFAULT -> {
                Object value = run(a[0]);
                yield value == null ? run(a[1]) : value;
            }
            case LOOP -> {
                int count = Math.min(256, (int)number(run(a[0])));
                for (int i = 0; i < count && steps > 0 && flow == null; i++) {
                    run(a[1]);
                    if (flow == Op.BREAK) { flow = null; break; }
                    if (flow == Op.CONTINUE) flow = null;
                }
                yield null;
            }
            case RETURN -> { result = run(a[0]); flow = Op.RETURN; yield null; }
            case BREAK, CONTINUE -> { flow = e.op; yield null; }
            case POSITIVE -> number(run(a[0]));
            case NEGATE -> -number(run(a[0]));
            case LOGICAL_NOT -> bool(!truth(run(a[0])));
            case AND -> bool(truth(run(a[0])) && truth(run(a[1])));
            case OR -> bool(truth(run(a[0])) || truth(run(a[1])));
            case CALL -> invoke(e);
            default -> binary(e.op, run(a[0]), run(a[1]));
        };
    }

    private static float binary(Op op, Object left, Object right) {
        float a = number(left), b = number(right);
        return switch (op) {
            case ADD -> finite(a + b);
            case SUB -> finite(a - b);
            case MUL -> finite(a * b);
            case DIV -> b == 0 ? 0 : finite(a / b);
            case EQ, NEQ -> {
                boolean eq = left instanceof String || right instanceof String ? Objects.equals(left, right) : a == b;
                yield bool(eq == (op == Op.EQ));
            }
            case LT -> bool(a < b);
            case LTE -> bool(a <= b);
            case GT -> bool(a > b);
            case GTE -> bool(a >= b);
            default -> 0;
        };
    }

    private Object invoke(Expr expr) {
        String name = expr.name;
        Object[] args = expr.arguments;
        for (int i = 0; i < args.length; i++) {
            args[i] = run(expr.children[i]);
            if (steps < 0 || flow != null) return null;
        }
        if (name.startsWith("math.")) return math(name, args);
        if (args.length == 0) return lookup(name);
        return switch (name) {
            case "ysm.second_order", "ysm.first_order" -> filter(name, args);
            case "ysm.bone_rot", "ysm.bone_scale", "ysm.bone_pos" -> {
                Bone bone = args[0] instanceof String key ? (usingArmBones ? armBones : bones).get(key) : null;
                if (bone == null) yield null;
                yield switch (name) {
                    case "ysm.bone_rot" -> bone.rotation();
                    case "ysm.bone_pos" -> bone.position();
                    default -> bone.scale();
                };
            }
            case "q.position", "q.position_delta", "q.rotation_to_camera" ->
                    values.get(name + "." + (int)number(args[0]));
            case "q.is_item_name_any", "ysm.is_item_name_any" -> {
                String slot = Objects.toString(args[0], "").toLowerCase(Locale.ROOT);
                Object item = values.get("ysm." + (slot.contains("offhand") ? "offhand" : "mainhand"));
                boolean match = false;
                for (int i = 1; i < args.length; i++) if (item != null && item.equals(args[i])) match = true;
                yield bool(match);
            }
            default -> lookup(name);
        };
    }

    private static final Object[] NO_ARGS = {};
    private static float arg(Object[] args, int i, float defaultValue) {
        return i < args.length ? number(args[i]) : defaultValue;
    }

    private float filter(String type, Object[] args) {
        float input = arg(args, 1, 0);
        if (!(args[0] instanceof String key) || key.isEmpty()) return input;
        Spring motion = springs.get(key);
        if (motion == null) {
            if (springs.size() >= 4096) return input;
            springs.put(key, new Spring(frame, input));
            return input;
        }
        if (motion.frame != frame) {
            float dt = argTime();
            float frequency = arg(args, 2, 1);
            if (type.equals("ysm.first_order")) {
                motion.value += (input - motion.value) * Math.clamp(dt / Math.max(.001f, frequency), 0, 1);
            } else {
                motion.step(dt, input, frequency, arg(args, 3, 1), arg(args, 4, 1));
            }
            motion.frame = frame;
        }
        return finite(motion.value);
    }

    private float argTime() {
        Object dt = values.get("q.delta_time");
        return dt == null ? .05f : Math.clamp(number(dt), 0, .1f);
    }

    // Following YSM's named first/second-order channels. Bound the solver work even for long stalls.
    private static final class Spring {
        long frame;
        double value, speed, previous;

        Spring(long frame, float initial) {
            this.frame = frame;
            value = previous = initial;
        }

        void step(float dt, float input, float frequency, float damping, float response) {
            if (dt <= 0 || frequency <= 0) return;
            double omega = 2 * Math.PI * Math.min(5, frequency);
            double drag = 2 * Math.clamp(damping, 0, 1) * omega;
            double feed = .5 * response * drag * (input - previous) / dt;
            previous = input;
            int parts = Math.max(1, (int)Math.ceil(dt * omega * 3));
            double ds = dt / parts;
            for (int i = 0; i < parts; i++) {
                value += ds * speed;
                speed += ds * ((input - value) * omega * omega + feed - drag * speed);
            }
            if (!Float.isFinite((float)value) || !Float.isFinite((float)speed)) {
                value = input;
                speed = 0;
            }
        }
    }

    private static float wrap(float angle) {
        float cycle = angle % 360;
        return cycle < -180 ? cycle + 360 : cycle >= 180 ? cycle - 360 : cycle;
    }

    private float math(String name, Object[] args) {
        float a = arg(args, 0, 0), b = arg(args, 1, 0), c = arg(args, 2, 0);
        return finite(switch (name) {
            case "math.abs" -> Math.abs(a);
            case "math.sin" -> Math.sin(Math.toRadians(a));
            case "math.cos" -> Math.cos(Math.toRadians(a));
            case "math.tan" -> Math.tan(Math.toRadians(a));
            case "math.acos" -> Math.acos(a);
            case "math.asin" -> Math.asin(a);
            case "math.atan" -> Math.atan(a);
            case "math.atan2" -> Math.atan2(a, b);
            case "math.ceil" -> Math.ceil(a);
            case "math.floor" -> Math.floor(a);
            case "math.round" -> Math.round(a);
            case "math.trunc" -> a < 0 ? Math.ceil(a) : Math.floor(a);
            case "math.max" -> Math.max(a, b);
            case "math.min" -> Math.min(a, b);
            case "math.clamp" -> Math.min(c, Math.max(b, a));
            case "math.sign" -> Math.signum(a);
            case "math.sqrt" -> Math.sqrt(a);
            case "math.pow" -> Math.pow(a, b);
            case "math.exp" -> Math.exp(a);
            case "math.ln" -> Math.log(a);
            case "math.mod" -> b == 0 ? 0 : a % b;
            case "math.lerp" -> a + (b - a) * c;
            case "math.lerprotate" -> a + wrap(b - a) * c;
            case "math.min_angle" -> wrap(a);
            case "math.hermite", "math.hermite_blend" -> a * a * (3 - 2 * a);
            case "math.random" -> a + random.nextFloat() * (b - a);
            case "math.randomi", "math.random_integer" -> Math.floor(a + random.nextFloat() * (b + 1 - a));
            case "math.die_roll", "math.die_roll_integer" -> {
                double sum = 0;
                for (int i = 0; i < Math.min((int)a, 64); i++) {
                    double r = random.nextDouble();
                    sum += name.equals("math.die_roll") ? b + r * (c - b) : Math.floor(b + r * (c + 1 - b));
                }
                yield sum;
            }
            default -> 0;
        });
    }
}
