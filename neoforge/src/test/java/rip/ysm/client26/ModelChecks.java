package rip.ysm.client26;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.*;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import rip.ysm.client26.AnimationSet.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.joml.Matrix4f;

public final class ModelChecks {
    private interface Action { void run() throws Exception; }

    private static void rejected(Action action) throws Exception {
        try { action.run(); } catch (IOException expected) { return; }
        throw new AssertionError("Invalid input accepted");
    }

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void checkProfile(Path root) throws Exception {
        Path file = root.resolve("test.json");
        check(CompiledModel.Profile.read(file).scale() == 1);
        Files.writeString(file, """
                {"hidden":["stand"],"aliases":{"arm2":"LeftArm"},"scale":0.75,"patchTextures":[2,3],"simpleCrouch":true}
                """);
        var profile = CompiledModel.Profile.read(file);
        check(profile.scale() == .75f);
        check(profile.firstPersonArm() && profile.firstPersonScale() == 1f);
        check(profile.simpleCrouch() && !CompiledModel.Profile.DEFAULT.simpleCrouch());
        check(Math.abs(Motion.crouchPitch("upbody") + Motion.crouchPitch("head")) < 1e-6);
        check(Math.abs(Motion.crouchPitch("rightleg") + Motion.crouchPitch("rightlowerleg")
                + Motion.crouchPitch("rightfoot")) < 1e-6);
        check(profile.patchTextures().equals(Set.of(2, 3)));
        Files.writeString(file, "{\"firstPersonArm\":false,\"firstPersonScale\":1.25}");
        var fpProfile = CompiledModel.Profile.read(file);
        check(!fpProfile.firstPersonArm() && fpProfile.firstPersonScale() == 1.25f);
        Files.writeString(file, "{\"firstPersonScale\":0}");
        rejected(() -> CompiledModel.Profile.read(file));
        Files.writeString(file, "{\"firstPersonScale\":-1}");
        rejected(() -> CompiledModel.Profile.read(file));
        Files.writeString(file, "{\"firstPersonScale\":5}");
        rejected(() -> CompiledModel.Profile.read(file));
        var geo = new RawGeometry();
        for (String name : List.of("prop", "arm2", "stand")) {
            var bone = new RawBone();
            bone.name = name;
            bone.parentName = name.equals("prop") ? "stand" : "";
            var cube = new RawCube();
            cube.faces.add(new RawFace());
            bone.cubes.add(cube);
            geo.bones.add(bone);
        }
        var result = ModelPack.bake(geo, new RawAnimationFile(), profile);
        check(result.size() == 1 && result.getFirst().role().equals("LeftArm"));
        check(result.getFirst().bone().name.equals("arm2"));
        Files.writeString(file, "{\"hidden\":[\"arm2\",\"stand\"]}");
        rejected(() -> ModelPack.bake(geo, new RawAnimationFile(), CompiledModel.Profile.read(file)));
        Files.writeString(file, "{\"scale\":0}");
        rejected(() -> CompiledModel.Profile.read(file));
        Files.writeString(file, "{\"patchTextures\":[1]}");
        rejected(() -> CompiledModel.Profile.read(file));
    }

    private static Key[] constant(float x) {
        Scalar[] values = {new Scalar(x, 0), new Scalar(0, 0), new Scalar(0, 0)};
        return new Key[]{new Key(0, 0, values, values)};
    }

    private static Clip layer(String name, float value, float weight) {
        Track sample = new Track(0, constant(value), constant(value), new Key[0]);
        return new Clip(name, 1, 1, new Scalar(weight, 0), new Track[]{sample}, new Event[0]);
    }

    private static void checkLayering(Path root, ModelPack original) throws IOException {
        Path empty = root.resolve("empty.oya");
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(empty)))) {
            out.writeInt(0x4f594101);
            out.writeUTF("test");
            // Empty clips, controllers, menu, bindings, forms, init and textures.
            for (int i = 0; i < 7; i++) out.writeInt(0);
            var code = new ByteArrayOutputStream();
            try (var expr = new DataOutputStream(code)) {
                expr.writeUTF("READ");
                expr.writeUTF("ctrl.sneaking");
            }
            out.writeInt(1);
            out.writeInt(code.size());
            code.writeTo(out);
        }
        var set = AnimationSet.read(empty, "test", original.joints(), CompiledModel.Profile.DEFAULT);
        var pack = new ModelPack(original.joints(), original.width(), original.height(), Map.of(),
                original.png(), null, 1, 1, false, set, List.of(), Map.of(), true, 1f);
        set.main.put("pre_parallel0", layer("pre_parallel0", 70, 1));
        set.main.put("idle", layer("idle", 10, 1));
        set.arm.put("hold_mainhand:sword", layer("hold_mainhand:sword", 20, 1));
        set.main.put("parallel0", layer("parallel0", -7, 1));
        set.main.put("parallel1", layer("parallel1", 3, .5f));
        var a = new Animator(pack);
        for (int tick = 0; tick < 4; tick++) {
            check(a.begin(tick * .05f));
            a.animate("idle", "minecraft:iron_sword", "", false, false);
            check(a.pose(0)[0] == 14.5f && a.pose(0)[3] == -2);
        }
        // Once a state machine owns this slot it blends normally, without also
        // invoking the same clip a second time as an independent parallel layer.
        var state = new State("start", 0, new Ref[]{new Ref("parallel1", 0)}, new Ref[0], new int[0], new int[0]);
        set.controllers.put("player.parallel_1", new Controller("player.parallel_1", state, Map.of("start", state)));
        a = new Animator(pack);
        check(a.begin(0));
        a.animate("idle", "minecraft:iron_sword", "", false, false);
        check(a.pose(0)[0] == 8 && a.pose(0)[3] == -2);
        set.controllers.clear();
        set.main.clear();
        set.main.put("standing", layer("standing", 12, 1));
        set.main.put("lowered", layer("lowered", 20, 1));
        var standing = new State("a", .4f, new Ref[]{new Ref("standing", 0)},
                new Ref[]{new Ref("b", 1)}, new int[0], new int[0]);
        var lowered = new State("b", .25f, new Ref[]{new Ref("lowered", 0)}, new Ref[0], new int[0], new int[0]);
        set.controllers.put("player.pre_parallel_6", new Controller("player.pre_parallel_6", standing,
                Map.of("a", standing, "b", lowered)));
        a = new Animator(pack);
        frame(a, pack, 0, "idle");
        frame(a, pack, .125f, "sneaking");
        check(a.pose(0)[0] == 12);
        frame(a, pack, .25f, "sneaking");
        check(a.pose(0)[0] == 16 && a.pose(0)[3] == 16);
        frame(a, pack, .375f, "sneaking");
        check(a.pose(0)[0] == 20 && a.pose(0)[3] == 20);
        System.out.println("Layer checks passed: held item, legacy parallel rotation and controller blending.");
    }

    private static void writeBone(DataOutputStream out, String name, String parent) throws IOException {
        out.writeUTF(name);
        out.writeUTF(parent);
        for (int i = 0; i < 6; i++) out.writeFloat(0f);
        out.writeInt(1); // one face
        out.writeFloat(0f); out.writeFloat(0f); out.writeFloat(1f);
        for (int v = 0; v < 4; v++) {
            out.writeFloat(v == 1 || v == 2 ? 1f : 0f);
            out.writeFloat(v >= 2 ? 1f : 0f);
            out.writeFloat(0f);
            out.writeFloat(0f);
            out.writeFloat(0f);
        }
    }

    private static void writeOyc(Path file, int magic, String key, byte[] png, List<String> armBones) throws IOException {
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(file)))) {
            out.writeInt(magic);
            out.writeUTF(key);
            out.writeFloat(1f); out.writeFloat(1f);
            out.writeInt(1);
            writeBone(out, "Root", "");
            out.writeInt(0); // clips
            out.writeInt(1); // textures
            out.writeInt(png.length);
            out.write(png);
            if (magic == 0x4f594302) {
                out.writeInt(armBones.size());
                for (String name : armBones) writeBone(out, name, "");
            }
        }
    }

    private static void writeConstClip(DataOutputStream out, String group, String id, String bone, float rx) throws IOException {
        out.writeUTF(group);
        out.writeUTF(id);
        out.writeFloat(1f);
        out.writeInt(1); // loop
        out.writeFloat(1f); out.writeInt(0); // weight
        out.writeInt(1); // tracks
        out.writeUTF(bone);
        out.writeInt(1); // rotation keys
        out.writeFloat(0f); out.writeInt(0); out.writeBoolean(false);
        out.writeFloat(rx); out.writeInt(0);
        out.writeFloat(0f); out.writeInt(0);
        out.writeFloat(0f); out.writeInt(0);
        out.writeInt(0); // position keys
        out.writeInt(0); // scale keys
        out.writeInt(0); // events
    }

    private static void checkFirstPerson(Path root, ModelPack red) throws Exception {
        check(red.armJoints().size() == 6);
        for (int i = 0; i < red.armJoints().size(); i++) check(red.armJoints().get(i).parent() < i);
        check(red.armJoints().stream().anyMatch(j -> j.bone().name.equals("LeftArm")));
        check(red.armJoints().stream().anyMatch(j -> j.bone().name.equals("RightArm")));
        check(red.fpArmClips().containsKey("parallel0"));

        // OYC v1 backwards compatibility and OYC v2 arm mesh round trip.
        Path custom = Files.createDirectories(root.resolve("fp-cache/custom"));
        Path compiled = Files.createDirectories(root.resolve("fp-cache/compiled"));
        Path v1Model = custom.resolve("v1.ysm");
        Files.write(v1Model, new byte[]{10, 20, 30});
        writeOyc(compiled.resolve(CompiledModel.contentKey(v1Model) + ".oyc"),
                0x4f594301, CompiledModel.contentKey(v1Model), red.png(), List.of());
        var v1Pack = ModelPack.load(custom, "v1.ysm", 1);
        check(v1Pack.armJoints().isEmpty());

        Path v2Model = custom.resolve("v2.ysm");
        Files.write(v2Model, new byte[]{40, 50, 60});
        String v2Key = CompiledModel.contentKey(v2Model);
        writeOyc(compiled.resolve(v2Key + ".oyc"),
                0x4f594302, v2Key, red.png(), List.of("LeftArm", "RightArm", "Background"));
        var v2Pack = ModelPack.load(custom, "v2.ysm", 1);
        check(v2Pack.armJoints().size() == 3);
        check(v2Pack.armJoints().get(2).bone().name.equals("Background"));

        // OYA v2 first-person layering, armor matching, controller isolation, and reset.
        Path fpOya = root.resolve("fp.oya");
        try (var out = new DataOutputStream(new GZIPOutputStream(Files.newOutputStream(fpOya)))) {
            out.writeInt(0x4f594102);
            out.writeUTF(v2Key);
            out.writeInt(4); // clips
            writeConstClip(out, "fp_arm", "parallel0", "LeftArm", 5f);
            writeConstClip(out, "fp_arm", "chest:default", "LeftArm", 15f);
            writeConstClip(out, "fp_arm", "chest$minecraft:diamond_chestplate", "LeftArm", 30f);
            writeConstClip(out, "fp_arm", "sleeve_on", "LeftArm", 20f);
            out.writeInt(1); // controllers
            out.writeUTF("fp.arm");
            out.writeUTF("fp.arm.misc");
            out.writeUTF("off");
            out.writeInt(2); // states
            out.writeUTF("off"); out.writeFloat(0f);
            out.writeInt(0); // anims
            out.writeInt(1); out.writeUTF("on"); out.writeInt(1); // transition if prog #1
            out.writeInt(0); out.writeInt(0); // enter/exit
            out.writeUTF("on"); out.writeFloat(0f);
            out.writeInt(1); out.writeUTF("sleeve_on"); out.writeInt(0);
            out.writeInt(0); out.writeInt(0); out.writeInt(0);
            for (int i = 0; i < 5; i++) out.writeInt(0); // menu, bindings, forms, init, textures
            var code = new ByteArrayOutputStream();
            try (var expr = new DataOutputStream(code)) {
                expr.writeUTF("READ");
                expr.writeUTF("r.sleeve");
            }
            out.writeInt(1);
            out.writeInt(code.size());
            code.writeTo(out);
        }
        var fpSet = AnimationSet.read(fpOya, v2Key, red.joints(), v2Pack.armJoints(), CompiledModel.Profile.DEFAULT);
        var fpPack = new ModelPack(red.joints(), red.width(), red.height(), Map.of(), red.png(), null, 1, 1, false,
                fpSet, v2Pack.armJoints(), Map.of(), true, 1f);
        var a = new Animator(fpPack);
        check(a.hasFirstPersonAnimation());
        for (int tick = 0; tick < 3; tick++) {
            check(a.beginFirstPerson(tick * .05f));
            a.animateFirstPerson("", "", "", "");
            check(a.armPose(0)[0] == 5f);
        }
        check(a.beginFirstPerson(.2f));
        a.animateFirstPerson("", "minecraft:iron_chestplate", "", "");
        check(a.armPose(0)[0] == 15f);
        check(a.beginFirstPerson(.25f));
        a.animateFirstPerson("", "minecraft:diamond_chestplate", "", "");
        check(a.armPose(0)[0] == 30f);
        check(a.beginFirstPerson(.3f));
        a.animateFirstPerson("", "", "", "");
        check(a.armPose(0)[0] == 5f);
        a.vm.set("r.sleeve", 1f);
        check(a.beginFirstPerson(.35f));
        a.animateFirstPerson("", "", "", "");
        check(a.armPose(0)[0] == 25f);
        // Third-person evaluation must stay isolated from fp.arm.* controllers and fpParallel.
        check(a.begin(.4f));
        a.animate("idle", "", "", false, false);
        check(a.pose(0)[0] == 0f);
        a.reset();
        check(a.vm.get("r.sleeve") == 0f);
        check(a.beginFirstPerson(0f));
        a.animateFirstPerson("", "", "", "");
        check(a.armPose(0)[0] == 5f);
        System.out.println("First-person checks passed: OYC v1/v2, OYA v2, armor priority, controller isolation and reset.");
    }

    private static void checkPrepared(Path dir) throws Exception {
        int models = 0, skins = 0, actions = 0, options = 0, controllers = 0;
        for (String name : ModelPack.list(dir)) {
            if (!name.endsWith(".ysm") && !name.endsWith(".mxc")) continue;
            var main = ModelPack.load(dir, name, 0);
            check(main.textureSlot() == 1 && !main.joints().isEmpty());
            if (main.animations() != null) {
                var set = main.animations();
                var animator = new Animator(main);
                var peerPack = ModelPack.load(dir, name, 1);
                var peer = new Animator(peerPack);
                String key = ModelCatalog.key(dir, name);
                int revision = 1;
                check(!animator.play("__missing__"));
                check(!animator.configure("__missing__", 0));
                for (String id : animator.actions().keySet()) {
                    animator.reset();
                    check(animator.playing().isEmpty());
                    frame(animator, main, 0, "idle");
                    var form = set.forms.get(id);
                    if (form != null) {
                        check(!animator.configure(id, Float.NaN));
                        if (form.choices().length != 0) {
                            check(!animator.configure(id, form.choices().length));
                            for (int i = 0; i < form.choices().length; i++) {
                                check(animator.configure(id, i));
                                check(animator.value(id) == i);
                            }
                        } else check(animator.configure(id, form.type().equals("checkbox") ? 1 : form.max()));
                        options++;
                    } else {
                        check(animator.play(id) && animator.playing().equals(id));
                        actions++;
                    }
                    for (int tick = 1; tick <= 21; tick++) {
                        frame(animator, main, tick * .2f, "idle");
                        if (tick == 2) {
                            var published = animator.snapshot(key, 1, revision++);
                            peer.receive(published, 0);
                            frame(peer, peerPack, tick * .2f, "idle");
                            check(peer.playing().equals(animator.playing()));
                            if (form != null) check(peer.value(id) == animator.value(id));
                            else if (published.action() > 0 && !set.extra.get(id).ended(2.5f)) {
                                // A peer was still tracked, but no frames ran while looking away.
                                peer.receive(published, 40);
                                frame(peer, peerPack, 2.4f, "idle");
                                check(peer.snapshot(key, 1, revision - 1).age() == published.age() + 40);
                                peer.receive(published, 41);
                                frame(peer, peerPack, 2.45f, "idle");
                                check(peer.snapshot(key, 1, revision - 1).age() == published.age() + 41);
                            }
                        }
                    }
                    animator.vm.set("r.check_stop", 17);
                    float previous = animator.value(id);
                    animator.stop();
                    check(animator.playing().isEmpty() && animator.vm.get("r.check_stop") == 17);
                    var stopped = animator.snapshot(key, 1, revision - 1);
                    peer.receive(stopped, 0);
                    frame(peer, peerPack, 4.3f, "idle");
                    check(peer.playing().isEmpty() && peer.vm.get("r.check_stop") == 0);
                    for (var field : stopped.variables().entrySet())
                        check(field.getValue().equals(peer.snapshot(key, 1, revision - 1).variables().get(field.getKey())));
                    if (form != null) check(animator.value(id) == previous);
                    animator.reset();
                    check(animator.vm.get("r.check_stop") == 0);
                }
                animator.reset();
                int tick = 0;
                for (String move : List.of("idle", "walk", "run", "jump", "sneaking", "sit", "idle"))
                    for (int i = 0; i < 8; i++) frame(animator, main, tick++ / 20f, move);
                if (!main.armJoints().isEmpty()) {
                    check(animator.beginFirstPerson(tick / 20f));
                    animator.animateFirstPerson("", "", "", "");
                    for (int i = 0; i < main.armJoints().size(); i++)
                        for (float v : animator.armPose(i)) check(Float.isFinite(v));
                }
                controllers += set.controllers.size();
            }
            for (int i = 1; i <= main.textureCount(); i++) {
                var skin = i == 1 ? main : ModelPack.load(dir, name, i);
                check(skin.textureSlot() == i && skin.joints().size() == main.joints().size());
                check(javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(skin.png())) != null);
                if (skin.basePng() != null) check(i > 1 && Arrays.equals(main.png(), skin.basePng()));
                skins++;
            }
            models++;
        }
        check(models > 0);
        System.out.println("Prepared model checks passed: " + models + " models, " + skins + " skins");
        System.out.println("Animator samples: " + actions + " actions, " + options + " forms, " + controllers + " state machines");
    }

    private static void frame(Animator animator, ModelPack pack, float time, String movement) {
        check(animator.begin(time));
        animator.vm.set("q.is_on_ground", movement.equals("jump") ? 0 : 1);
        animator.vm.set("q.health", 20);
        animator.vm.set("q.max_health", 20);
        animator.vm.set("ysm.food_level", 20);
        animator.animate(movement, "", "", false, false);
        check(!animator.begin(time));
        for (int i = 0; i < pack.joints().size(); i++)
            for (float v : animator.pose(i)) check(Float.isFinite(v));
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of(args[0]), "ysm-models-");
        try {
            SyncChecks.packets();
            checkProfile(root);
            if (args.length > 1) checkPrepared(Path.of(args[1]));
            check(!Motion.drawable(new Matrix4f().scaling(0)));
            check(!Motion.drawable(new Matrix4f().translation(Float.NaN, 0, 0)));
            Path dummy = root.resolve("missing.ysm");
            Files.write(dummy, new byte[]{1,2,3});
            rejected(() -> ModelPack.load(root, "missing.ysm", 0));
            var incomplete = ModelCatalog.scan(root, () -> false);
            check(!incomplete.keys().containsKey("missing.ysm"));
            check(incomplete.missingCaches().equals(Set.of(CompiledModel.contentKey(dummy))));
            Files.delete(dummy);
            var red = ModelPack.load(root, "default", 0);
            var blue = ModelPack.load(root, "default", 2);
            checkLayering(root, red);
            checkFirstPerson(root, red);
            check(red.joints().size() == 64 && red.textureCount() == 2);
            check(!Arrays.equals(red.png(), blue.png()));
            rejected(() -> ModelPack.load(root, "default", 3));
            rejected(() -> ModelPack.load(root, "..", 0));
            var leg = red.joints().stream().filter(j -> j.bone().name.equals("RightLeg")).findFirst().orElseThrow();
            var walk = leg.tracks().get("walk");
            Matrix4f start = new Matrix4f(), end = new Matrix4f();
            Motion.pose(start, leg.bone(), walk, 0, 0, 0, 0);
            Motion.pose(end, leg.bone(), walk, .5f, 0, 0, 0);
            check(start.isFinite() && end.isFinite() && !start.equals(end));
            for (int i = 0; i < red.joints().size(); i++) check(red.joints().get(i).parent() < i);

            Path folder = root.resolve("测试 model");
            try (var out = new ZipOutputStream(Files.newOutputStream(root.resolve("test.zip")))) {
                for (String name : List.of("ysm.json", "models/main.json", "models/arm.json", "textures/default.png",
                        "textures/blue.png", "animations/main.animation.json", "animations/fp.arm.animation.json")) {
                    try (var in = ModelChecks.class.getResourceAsStream("/openysm/default/" + name)) {
                        byte[] bytes = Objects.requireNonNull(in).readAllBytes();
                        out.putNextEntry(new ZipEntry("nested/" + name));
                        out.write(bytes);
                        out.closeEntry();
                        Files.createDirectories(folder.resolve(name).getParent());
                        Files.write(folder.resolve(name), bytes);
                    }
                }
            }
            check(ModelPack.list(root).size() == 3);
            var catalog = ModelCatalog.scan(root, () -> false);
            check(catalog.keys().size() == 3 && catalog.names().size() == 3);
            check(ModelCatalog.scan(root, () -> true).equals(ModelCatalog.EMPTY));
            for (String file : List.of("测试 model", "test.zip")) {
                var loaded = ModelPack.load(root, file, 0);
                check(Arrays.equals(red.png(), loaded.png()));
                check(loaded.armJoints().size() == 6 && loaded.fpArmClips().containsKey("parallel0"));
            }
            Files.delete(folder.resolve("models/arm.json"));
            check(ModelPack.load(root, "测试 model", 0).armJoints().isEmpty());
            Path index = folder.resolve("ysm.json");
            String manifest = Files.readString(index);
            Files.writeString(index, manifest.replace("models/arm.json", "../outside.json"));
            rejected(() -> ModelPack.load(root, "测试 model", 0));
            rejected(() -> ModelCatalog.key(root, "测试 model"));
            Files.writeString(index, manifest.replace("models/main.json", "../outside.json"));
            rejected(() -> ModelPack.load(root, "测试 model", 0));
            rejected(() -> ModelCatalog.key(root, "测试 model"));
            RawGeometry cycle = new RawGeometry();
            RawBone self = new RawBone();
            self.name = self.parentName = "Root";
            cycle.bones.add(self);
            rejected(() -> ModelPack.bake(cycle, new RawAnimationFile()));
            System.out.println("OpenYSM checks passed: geometry, animation, textures, directory, ZIP and invalid inputs.");
        } finally {
            try (var files = Files.walk(root)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
    }
}
