package rip.ysm.client26;

import java.util.*;
import rip.ysm.client26.AnimationSet.*;
import rip.ysm.sync26.ModelState;

/** Mutable state belongs to one avatar. No animation programs are run by the file loader. */
final class Animator {
    private static final String[] ARMOR_SLOTS = {"head", "chest", "legs", "feet"};
    private final AnimationSet set;
    final Molang vm;
    private final List<Machine> machines = new ArrayList<>(), fpMachines = new ArrayList<>();
    private final Set<String> linked = new HashSet<>(), fpLinked = new HashSet<>();
    private final List<Clip> pre = new ArrayList<>(), post = new ArrayList<>(), fpParallel = new ArrayList<>();
    @SuppressWarnings("unchecked")
    private final List<String>[] fpArmorTags = new List[4];
    private final ItemLayer mainHand = new ItemLayer(), offHand = new ItemLayer(), useHand = new ItemLayer();
    private final ItemLayer[] fpArmor = {new ItemLayer(), new ItemLayer(), new ItemLayer(), new ItemLayer()};
    private final float[][] pose, armPose;
    private float[] transitionPose, fpTransitionPose;
    private final boolean[] hidden, rotated, armHidden, armRotated;
    private final String texture;
    private final Map<String, Float> selections = new LinkedHashMap<>();
    private Clip action, primary, swing;
    private float elapsed, last = -1, dt, actionTime, primaryTime, swingTime, fpElapsed, fpLast = -1, fpDt;
    private boolean fresh = true, fpFresh = true, initDone, starting, swinging;
    private int work;
    private String locomotion = "";
    private final List<String> sharedNames, actionNames;
    private int sequence;
    private ModelState pending, applied;
    private float remoteTime;

    Animator(ModelPack pack) {
        set = pack.animations();
        vm = set.vm;
        sharedNames = vm.sharedNames(set);
        actionNames = set.extra.keySet().stream().filter(set.menu::containsKey).sorted().toList();
        set.profile.initialVariables().forEach(vm::set);
        texture = pack.textureSlot() <= set.textures.size() ? set.textures.get(pack.textureSlot() - 1) : "";
        pose = new float[pack.joints().size()][9];
        hidden = new boolean[pose.length];
        rotated = new boolean[pose.length];
        for (int i = 0; i < pose.length; i++) {
            String name = pack.joints().get(i).bone().name;
            hidden[i] = set.profile.animationHidden().contains(name);
            vm.bindBone(name, pose[i], pack.joints().get(i).bone().rotation);
        }
        armPose = new float[pack.armJoints().size()][9];
        armHidden = new boolean[armPose.length];
        armRotated = new boolean[armPose.length];
        for (int i = 0; i < armPose.length; i++) {
            String name = pack.armJoints().get(i).bone().name;
            armHidden[i] = set.profile.animationHidden().contains(name);
            vm.bindArmBone(name, armPose[i], pack.armJoints().get(i).bone().rotation);
        }
        for (int i = 0; i < 4; i++) fpArmorTags[i] = new ArrayList<>();
        for (String id : set.fpArm.keySet()) {
            for (int slot = 0; slot < 4; slot++) {
                String prefix = ARMOR_SLOTS[slot] + "#";
                if (id.startsWith(prefix)) fpArmorTags[slot].add(id.substring(prefix.length()));
            }
        }
        for (var controller : set.controllers.values()) {
            boolean firstPerson = controller.name().startsWith("fp.arm.");
            (firstPerson ? fpMachines : machines).add(new Machine(controller, firstPerson));
            var target = firstPerson ? fpLinked : linked;
            for (var state : controller.states().values())
                for (var ref : state.animations()) target.add(ref.name());
        }
        for (int i = 0; i < 8; i++) {
            parallel(pre, "pre_parallel", i);
            parallel(post, "parallel", i);
            Clip fp = set.fpArm.get("parallel" + i);
            if (fp != null && fp.usable() && !fpLinked.contains(fp.name())
                    && !set.controllers.containsKey("fp.arm.parallel_" + i)) fpParallel.add(fp);
        }
    }

    private void parallel(List<Clip> target, String kind, int i) {
        Clip clip = set.main.get(kind + i);
        if (clip != null && clip.usable() && !linked.contains(clip.name())
                && !set.controllers.containsKey("player." + kind + "_" + i)) target.add(clip);
    }

    float[] pose(int i) { return pose[i]; }
    boolean rotated(int i) { return rotated[i]; }
    float[] armPose(int i) { return armPose[i]; }
    boolean armRotated(int i) { return armRotated[i]; }
    boolean hasFirstPersonAnimation() {
        return !fpMachines.isEmpty() || !fpParallel.isEmpty() || !set.fpArm.isEmpty();
    }
    boolean hasCrouchPose() {
        return (locomotion.equals("sneak") || locomotion.equals("sneaking")) && primary != null
                && primary.name().equals(locomotion) && primary.tracks().length > 0;
    }
    String playing() { return action == null ? "" : action.name(); }
    float cameraDistance(float base) {
        if (action == null) return base;
        float target = set.profile.frontCamera().getOrDefault(action.name(), 0f);
        if (target <= base) return base;
        float t = Math.min(1, actionTime / .32f);
        if (action.loop() == 2 && action.length() > 0)
            t = Math.min(t, Math.max(0, (action.length() - actionTime) / .35f));
        return base + (target - base) * t * t * (3 - 2 * t);
    }
    Map<String,String> actions() { return Collections.unmodifiableMap(set.menu); }

    boolean play(String id) {
        if (set.forms.containsKey(id)) {
            var form = set.forms.get(id);
            float old = value(id);
            if (form.choices().length > 0) return configure(id, (Math.round(old) + 1) % form.choices().length);
            if (form.type().equals("checkbox")) return configure(id, old == 0 ? 1 : 0);
            float value = old + (form.step() > 0 ? form.step() : 1);
            return configure(id, value > form.max() ? form.min() : value);
        }
        Clip next = set.extra.get(id);
        if (next == null || !next.usable()) return false;
        set.profile.actionVariables().getOrDefault(id, Map.of()).forEach(vm::set);
        action = next;
        sequence++;
        actionTime = 0;
        starting = true;
        return true;
    }

    void stop() {
        action = null;
        starting = false;
        actionTime = 0;
    }

    void reset() {
        stop();
        vm.reset();
        selections.clear();
        set.profile.initialVariables().forEach(vm::set);
        primary = swing = null;
        elapsed = 0;
        last = -1;
        dt = 0;
        fpElapsed = 0;
        fpLast = -1;
        fpDt = 0;
        fpTransitionPose = null;
        swinging = false;
        fresh = true;
        fpFresh = true;
        initDone = false;
        pending = applied = null;
        for (Machine machine : machines) machine.reset();
        for (Machine machine : fpMachines) machine.reset();
        for (ItemLayer layer : fpArmor) layer.reset();
    }

    float value(String id) {
        Form form = set.forms.get(id);
        if (form == null) return 0;
        // The value written by a radio label may be a model-specific code, not the label's index.
        if (selections.containsKey(id)) return selections.get(id);
        float initial = form.type().equals("range") && form.min() <= 1 && form.max() >= 1 ? 1 : 0;
        float value = vm.eval(form.read(), initial);
        if (form.choices().length > 0)
            return value < 0 || Math.round(value) >= form.choices().length ? 0 : Math.round(value);
        return value;
    }

    boolean configure(String id, float value) {
        Form form = set.forms.get(id);
        if (form == null || !Float.isFinite(value)) return false;
        if (form.choices().length > 0) {
            int next = (int)value;
            if (next != value || next < 0 || next >= form.choices().length || form.choices()[next].condition() == 0) return false;
            vm.eval(form.choices()[next].condition(), 0);
        } else {
            if (form.write() == 0) return false;
            if (form.type().equals("checkbox")) {
                if (value != 0 && value != 1) return false;
            } else {
                if (value < form.min() || value > form.max()) return false;
                if (form.step() > 0)
                    value = Math.clamp(form.min() + form.step() * Math.round((value - form.min()) / form.step()),
                            form.min(), form.max());
            }
            vm.evalInput(form.write(), 0, value);
        }
        selections.put(id, value);
        return true;
    }

    void copySettings(Animator from) {
        from.selections.forEach(this::configure);
    }

    ModelState snapshot(String model, int texture, int revision) {
        int index = action == null ? 0 : actionNames.indexOf(action.name()) + 1;
        int ticks = index == 0 ? 0 : Math.clamp(Math.round(actionTime * 20), 0, ModelState.MAX_AGE);
        Map<Integer, Float> options = new LinkedHashMap<>(), values = new LinkedHashMap<>();
        for (var entry : selections.entrySet()) {
            if (options.size() == ModelState.MAX_FIELDS) break;
            int id = Integer.parseInt(entry.getKey().substring(3));
            if (id <= ModelState.MAX_INDEX && Math.abs(entry.getValue()) <= 10000)
                options.put(id, entry.getValue());
        }
        for (int i = 0; i < Math.min(ModelState.MAX_INDEX, sharedNames.size()); i++) {
            if (values.size() == ModelState.MAX_FIELDS) break;
            Float value = vm.sharedValue(sharedNames.get(i));
            if (value != null) values.put(i + 1, value);
        }
        return new ModelState(model, texture, revision, sequence, index, ticks, options, values);
    }

    void receive(ModelState state, int elapsedTicks) {
        if (applied != null && state.revision() != applied.revision()) reset();
        // One immutable snapshot is reused between packets. Leave small tick/frame
        // differences to interpolation, but recover from a gap in visible frames.
        remoteTime = (state.age() + Math.clamp(elapsedTicks, 0, ModelState.MAX_AGE - state.age())) / 20f;
        if (state == applied && (action == null || Math.abs(actionTime - remoteTime) <= .25f)) return;
        pending = state;
    }

    private boolean restore(ModelState state) {
        for (var option : state.options().entrySet()) {
            String id = "cfg" + option.getKey();
            if (!option.getValue().equals(selections.get(id))) configure(id, option.getValue());
        }
        boolean changed = applied == null || state.sequence() != applied.sequence() || state.action() != applied.action();
        if (changed) {
            stop();
            if (state.action() > 0 && state.action() <= actionNames.size())
                play(actionNames.get(state.action() - 1));
        }
        boolean seek = action != null && (changed || Math.abs(actionTime - remoteTime) > .25f);
        if (seek) {
            // Do not replay old timeline commands or add this frame's delta twice.
            // The sender already applied any outfit and transformation changes.
            actionTime = remoteTime;
            starting = false;
        }
        for (var field : state.variables().entrySet()) {
            if (field.getKey() <= sharedNames.size()) vm.set(sharedNames.get(field.getKey() - 1), field.getValue());
        }
        applied = state;
        pending = null;
        return seek;
    }

    boolean begin(float now) {
        if (last == now && !starting) return false;
        dt = last < 0 ? 0 : Math.clamp(now - last, 0f, .25f);
        last = now;
        elapsed += dt;
        vm.beginFrame();
        vm.set("q.delta_time", dt);
        vm.set("q.life_time", now);
        vm.text("ysm.texture_name", texture);
        work = 100_000;
        return true;
    }

    boolean beginFirstPerson(float now) {
        if (fpLast == now) return false;
        fpDt = fpLast < 0 ? 0 : Math.clamp(now - fpLast, 0f, .25f);
        fpLast = now;
        fpElapsed += fpDt;
        if (last != now) {
            vm.beginFrame();
            vm.set("q.delta_time", fpDt);
            vm.set("q.life_time", now);
            vm.text("ysm.texture_name", texture);
        }
        work = 100_000;
        return true;
    }

    private void run(int[] ids) {
        for (int id : ids) {
            if (--work < 0) break;
            vm.eval(id, 0);
        }
    }

    private void layers(String prefix) {
        for (var machine : machines)
            if (machine.slot.startsWith(prefix)) machine.advance();
    }

    private void fpLayers(String prefix) {
        for (var machine : fpMachines)
            if (machine.slot.startsWith(prefix)) machine.advance();
    }

    private Machine fpController(String slot) {
        for (var machine : fpMachines)
            if (machine.slot.equals(slot)) return machine;
        return null;
    }

    void animateFirstPerson(String headItem, String chestItem, String legsItem, String feetItem) {
        animateFirstPerson(new String[]{headItem, chestItem, legsItem, feetItem}, null);
    }

    void animateFirstPerson(String[] armorItems, java.util.function.BiPredicate<Integer, String> hasTag) {
        Arrays.fill(armRotated, false);
        for (int i = 0; i < armPose.length; i++) {
            Arrays.fill(armPose[i], 0);
            if (!armHidden[i]) armPose[i][6] = armPose[i][7] = armPose[i][8] = 1;
        }
        if (!initDone) {
            run(set.init);
            initDone = true;
        }
        vm.useArmBones(true);
        try {
            float prev = fpFresh ? -1 : fpElapsed - fpDt;
            fpLayers("misc");
            for (Clip clip : fpParallel)
                layer(clip, fpElapsed, prev, 1, true, armPose, armRotated, armHidden);
            fpLayers("parallel");
            for (int slot = 0; slot < 4; slot++) {
                Machine controller = fpController("armor_" + ARMOR_SLOTS[slot]);
                if (controller != null) {
                    controller.advance();
                    continue;
                }
                String item = armorItems != null && slot < armorItems.length && armorItems[slot] != null
                        ? armorItems[slot] : "";
                fpArmor[slot].apply(armorClip(slot, item, hasTag), fpFresh, fpDt, true);
            }
        } finally {
            vm.useArmBones(false);
        }
        fpFresh = false;
    }

    private Clip armorClip(int slot, String item, java.util.function.BiPredicate<Integer, String> hasTag) {
        if (item.isEmpty()) return null;
        String name = ARMOR_SLOTS[slot];
        Clip clip = set.fpArm.get(name + "$" + item);
        if (clip != null && clip.usable()) return clip;
        if (hasTag != null) {
            for (String tag : fpArmorTags[slot]) {
                if (hasTag.test(slot, tag)) {
                    clip = set.fpArm.get(name + "#" + tag);
                    if (clip != null && clip.usable()) return clip;
                }
            }
        }
        clip = set.fpArm.get(name + ":default");
        return clip != null && clip.usable() ? clip : null;
    }

    void animate(String movement, String mainItem, String offItem, boolean attacking, boolean using) {
        Arrays.fill(rotated, false);
        for (int i = 0; i < pose.length; i++) {
            Arrays.fill(pose[i], 0);
            if (!hidden[i]) pose[i][6] = pose[i][7] = pose[i][8] = 1;
        }
        if (!initDone) {
            run(set.init);
            initDone = true;
        }
        boolean seek = pending != null && restore(pending);
        if (!locomotion.equals(movement)) {
            vm.set("ctrl." + locomotion, 0);
            locomotion = movement;
        }
        vm.set("ctrl." + movement, 1);
        vm.set("ctrl.swing", attacking ? 1 : 0);
        vm.set("ctrl.use", using ? 1 : 0);
        vm.set("ctrl.cap", action == null ? 0 : 1);
        vm.text("ysm.animation_name", playing());

        // Follow OpenYSM's pre-parallel, movement, item, action, parallel, armour ordering.
        float prev = fresh ? -1 : elapsed - dt;
        for (Clip clip : pre) layer(clip, elapsed, prev, 1);
        layers("pre_parallel");
        layers("pre_main");
        Clip next = set.main.get(movement);
        if (next == null) next = set.main.get("idle");
        if (next != null) {
            float previous = primary != next || fresh ? -1 : primaryTime;
            primaryTime = previous < 0 ? 0 : previous + dt;
            primary = next;
            layer(primary, primaryTime, previous, 1);
        }
        layers("main");
        layers("post_main");
        layers("pre_hold");
        boolean useLeft = using && vm.get("q.using_offhand") != 0;
        offHand.apply(useLeft ? null : item("hold_offhand", offItem));
        mainHand.apply(attacking || (using && !useLeft) ? null : item("hold_mainhand", mainItem));
        layers("hold");
        layers("post_hold");
        layers("pre_swing");
        if (attacking && !swinging) {
            swing = item("swing", mainItem);
            if (swing == null) swing = set.main.get("swing_hand");
            swingTime = -1;
        }
        swinging = attacking;
        if (swing != null) {
            float previous = swingTime;
            swingTime = previous < 0 ? 0 : previous + dt;
            layer(swing, swingTime, previous, 1);
            if (swing.ended(swingTime) || !attacking && swingTime > .8f) swing = null;
        }
        layers("swing");
        layers("post_swing");
        layers("pre_use");
        useHand.apply(!using ? null : useLeft ? item("use_offhand", offItem) : item("use_mainhand", mainItem));
        layers("use");
        layers("post_use");
        layers("passenger");
        if (action != null) {
            float previous = starting ? -1 : actionTime;
            if (!starting && !seek) actionTime += dt;
            layer(action, actionTime, previous, 1);
            starting = false;
            if (action.loop() == 2 && action.ended(actionTime)) action = null;
        }
        // The original predicate-based parallel slots add their rotation to the
        // current pose. Pre-parallel and state machine slots use normal blending.
        for (Clip clip : post) layer(clip, elapsed, prev, 1, true);
        layers("parallel");
        layers("armor");
        fresh = false;
    }

    private final class ItemLayer {
        private Clip current;
        private float time;
        void reset() {
            current = null;
            time = 0;
        }
        void apply(Clip clip) {
            apply(clip, fresh, dt, false);
        }
        void apply(Clip clip, boolean isFresh, float delta, boolean firstPerson) {
            float previous = clip != current || isFresh ? -1 : time;
            current = clip;
            if (clip == null) return;
            time = previous < 0 ? 0 : previous + delta;
            if (firstPerson) layer(clip, time, previous, 1, false, armPose, armRotated, armHidden);
            else layer(clip, time, previous, 1);
        }
    }

    static String category(String item) {
        if (item.isEmpty()) return "empty";
        int colon = item.indexOf(':');
        String path = item.substring(colon + 1);
        return switch (path) {
            case "fishing_rod" -> "fishing";
            case "splash_potion", "lingering_potion" -> "throwable_potion";
            case "trident" -> "spear";
            case "bow", "crossbow", "shield", "spyglass" -> path;
            default -> {
                String suffix = path.substring(path.lastIndexOf('_') + 1);
                yield switch (suffix) {
                    case "sword", "axe", "pickaxe", "hoe", "shovel", "spear" -> suffix;
                    default -> "hold";
                };
            }
        };
    }

    private Clip item(String kind, String item) {
        if (item.isEmpty()) return null;
        Clip clip = handClip(kind + "$" + item);
        boolean using = kind.startsWith("use_");
        if (clip == null && using && vm.get("q.is_eating") != 0) clip = handClip(kind + ":eat");
        if (clip == null && using && vm.get("q.is_drinking") != 0) clip = handClip(kind + ":drink");
        if (clip == null) clip = handClip(kind + ":" + category(item));
        if (clip == null && kind.startsWith("hold_")) clip = handClip(kind + ":hold");
        return clip != null ? clip : handClip(kind);
    }

    private Clip handClip(String id) {
        Clip clip = set.arm.get(id);
        if (clip == null || !clip.usable()) clip = set.main.get(id);
        return clip != null && clip.usable() ? clip : null;
    }

    private Clip resolve(String id) {
        Clip clip = set.main.get(id);
        if (clip == null) clip = set.arm.get(id);
        return clip != null ? clip : set.extra.get(id);
    }

    private Clip resolveFp(String id) {
        Clip clip = set.fpArm.get(id);
        return clip != null && clip.usable() ? clip : null;
    }

    private final class Machine {
        final String slot;
        final Controller controller;
        final boolean firstPerson;
        State state, previous;
        float age, oldAge;
        Machine(Controller controller, boolean firstPerson) {
            this.controller = controller;
            this.firstPerson = firstPerson;
            slot = firstPerson ? controller.name().substring("fp.arm.".length())
                    : controller.name().replaceFirst("^player[.]", "");
        }
        void reset() { state = previous = null; }
        private Clip clip(String id) { return firstPerson ? resolveFp(id) : resolve(id); }
        void advance() {
            if (work <= 0) return;
            float step = firstPerson ? fpDt : dt;
            boolean entered = state == null;
            if (entered) {
                age = 0;
                state = controller.initial();
                run(state.enter());
            } else age += step;
            vm.set("q.anim_time", age);
            boolean all = true, any = false;
            for (Ref ref : state.animations()) {
                if (--work < 0) return;
                Clip clip = clip(ref.name());
                if (clip == null) continue;
                boolean ended = clip.ended(age);
                all &= ended;
                any |= ended;
            }
            vm.set("q.all_animations_finished", all ? 1 : 0);
            vm.set("q.any_animation_finished", any ? 1 : 0);
            for (Ref ref : state.transitions()) {
                if (--work < 0) return;
                State destination = controller.states().get(ref.name());
                if (destination == null || vm.eval(ref.condition(), 0) == 0) continue;
                run(state.exit());
                previous = state;
                oldAge = age;
                age = 0;
                state = destination;
                vm.set("q.anim_time", 0);
                run(state.enter());
                entered = true;
                break;
            }
            float from = entered ? -1 : age - step;
            float[][] targetPose = firstPerson ? armPose : pose;
            // OpenYSM uses the destination state's transition. Each branch must
            // start from the same pose, or shared bones lose part of the old pose
            // twice and momentarily bend back toward their rest angle.
            if (previous != null && age < state.blend()) {
                float[] scratch = firstPerson ? fpTransitionPose : transitionPose;
                if (scratch == null) {
                    scratch = new float[targetPose.length * 9];
                    if (firstPerson) fpTransitionPose = scratch;
                    else transitionPose = scratch;
                }
                for (int i = 0; i < targetPose.length; i++)
                    System.arraycopy(targetPose[i], 0, scratch, i * 9, 9);
                references(previous, oldAge, oldAge);
                // Save the outgoing pose and restore the lower-priority layers.
                int at = 0;
                for (float[] joint : targetPose) {
                    for (int k = 0; k < 9; k++) {
                        float value = joint[k];
                        joint[k] = scratch[at];
                        scratch[at++] = value;
                    }
                }
                references(state, age, from);
                float mix = age / state.blend();
                at = 0;
                for (float[] joint : targetPose) {
                    for (int k = 0; k < 9; k++) {
                        float start = scratch[at++];
                        if (start != joint[k]) joint[k] = start * (1 - mix) + joint[k] * mix;
                    }
                }
            } else {
                previous = null;
                references(state, age, from);
            }
        }
        void references(State state, float age, float prev) {
            float[][] targetPose = firstPerson ? armPose : pose;
            boolean[] targetRotated = firstPerson ? armRotated : rotated;
            boolean[] targetHidden = firstPerson ? armHidden : hidden;
            for (var ref : state.animations()) {
                if (--work < 0) return;
                vm.set("q.anim_time", age);
                float condition = vm.eval(ref.condition(), 1);
                if (condition > 0) layer(clip(ref.name()), age, prev, condition, false, targetPose, targetRotated, targetHidden);
            }
        }
    }

    private void events(Clip clip, float from, float to) {
        for (Event event : clip.events()) {
            if (--work < 0 || event.seconds() > to) break;
            if (event.seconds() > from) {
                vm.set("q.anim_time", event.seconds());
                run(event.programs());
            }
        }
    }

    private void layer(Clip clip, float age, float previous, float factor) {
        layer(clip, age, previous, factor, false);
    }

    private void layer(Clip clip, float age, float previous, float factor, boolean additiveRotation) {
        layer(clip, age, previous, factor, additiveRotation, pose, rotated, hidden);
    }

    private void layer(Clip clip, float age, float previous, float factor, boolean additiveRotation,
                       float[][] targetPose, boolean[] targetRotated, boolean[] targetHidden) {
        if (clip == null || !clip.usable() || work <= 0) return;
        float time = clip.local(age);
        if (clip.events().length > 0 && previous < age) {
            float from = previous < 0 ? -1 : clip.local(previous);
            if (previous >= 0 && clip.loop() == 1 && clip.length() > 0
                    && (int)(age / clip.length()) > (int)(previous / clip.length())) {
                events(clip, from, clip.length());
                from = -1;
            }
            events(clip, from, time);
        }
        vm.set("q.anim_time", time);
        float weight = Math.clamp(factor * clip.weight().value(vm), 0f, 1f);
        if (!(weight > 0)) return;
        for (Track track : clip.tracks()) {
            if (--work < 0) return;
            int i = track.joint();
            if (i < 0 || i >= targetPose.length) continue;
            if (track.rotation().length > 0) {
                channel(targetPose[i], 0, track.rotation(), time, weight, additiveRotation);
                targetRotated[i] = true;
            }
            if (track.position().length > 0) channel(targetPose[i], 3, track.position(), time, weight, false);
            if (track.scale().length > 0 && !targetHidden[i]) channel(targetPose[i], 6, track.scale(), time, weight, false);
        }
    }

    private float read(Scalar value, float current) {
        if (value.program() != 0) vm.set("this", current);
        return value.value(vm);
    }

    // The last key at the current time supplies its post vector. Approach the next key's pre vector.
    private void channel(float[] output, int offset, Key[] keys, float time, float weight, boolean additive) {
        int low = 0, high = keys.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (keys[mid].seconds() <= time) low = mid + 1;
            else high = mid;
        }
        Key from = keys[Math.max(0, low - 1)];
        Key to = low == 0 || low == keys.length ? null : keys[low];
        float t = to == null ? 0 : (time - from.seconds()) / (to.seconds() - from.seconds());
        for (int k = 0; k < 3; k++) {
            int axis = offset + k;
            float current = output[axis];
            float a = read(low == 0 ? from.before()[k] : from.after()[k], current);
            float value = a;
            if (to != null && t > 0) {
                float b = read(to.before()[k], current);
                if (from.easing() == 2) {
                    float p = low >= 2 ? read(keys[low - 2].after()[k], current) : a;
                    float n = low + 1 < keys.length ? read(keys[low + 1].before()[k], current) : b;
                    value = a + .5f * t * (b - p + t * (2 * p - 5 * a + 4 * b - n + t * (3 * (a - b) + n - p)));
                } else value = a + (b - a) * t;
            }
            float next = additive ? current + value * weight : weight == 1 ? value : current + (value - current) * weight;
            if (Float.isFinite(next)) output[axis] = next;
        }
    }
}
