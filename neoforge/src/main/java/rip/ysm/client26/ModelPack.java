package rip.ysm.client26;

import com.elfmcys.yesstevemodel.resource.BedrockParser;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.*;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import java.util.stream.Stream;

record ModelPack(List<Joint> joints, float width, float height, Map<String, RawAnimation> clips,
                 byte[] png, byte[] basePng, int textureSlot, int textureCount, boolean simpleCrouch,
                 AnimationSet animations, List<Joint> armJoints, Map<String, RawAnimation> fpArmClips,
                 boolean firstPersonArm, float firstPersonScale) {
    record Joint(RawBone bone, String role, int parent, List<RawFace> faces, Map<String, RawBoneAnimation> tracks) {}

    private interface Source {
        InputStream open(String name) throws IOException;
        default byte[] read(String name, int maxMiB) throws IOException {
            if (name.isBlank() || name.contains("\\") || name.contains(":") || name.startsWith("/")
                    || Arrays.asList(name.split("/")).contains("..")) throw new IOException("非法资源路径 " + name);
            try (InputStream in = open(name)) {
                if (in == null) throw new FileNotFoundException(name);
                int limit = maxMiB << 20;
                byte[] bytes = in.readNBytes(limit + 1);
                if (bytes.length > limit) throw new IOException(name + " 超出大小限制");
                return bytes;
            }
        }
    }

    static boolean isCompiled(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".ysm") || name.endsWith(".mxc");
    }

    static List<String> list(Path root) throws IOException {
        Files.createDirectories(root);
        try (Stream<Path> files = Files.list(root)) {
            return Stream.concat(Stream.of("default"), files
                .filter(p -> !Files.isSymbolicLink(p))
                .filter(p -> Files.isRegularFile(p.resolve("ysm.json")) ||
                        Files.isRegularFile(p) && (isCompiled(p) || p.toString().toLowerCase(Locale.ROOT).endsWith(".zip")))
                .map(p -> p.getFileName().toString()).filter(n -> !n.equals("default")).sorted()).toList();
        }
    }

    static ModelPack load(Path root, String name, int texture) throws IOException {
        if (name.equals("default"))
            return read(n -> ModelPack.class.getResourceAsStream("/openysm/default/" + n), texture);
        if (!list(root).contains(name)) throw new IOException("模型不存在，请用 /openysm list 查看");
        Path dir = root.resolve(name).toRealPath();
        if (!dir.startsWith(root.toRealPath())) throw new IOException("模型路径越界");
        if (Files.isDirectory(dir)) {
            return read(n -> {
                Path candidate = dir.resolve(n);
                if (Files.notExists(candidate, LinkOption.NOFOLLOW_LINKS)) return null;
                Path file = candidate.toRealPath();
                if (!file.startsWith(dir) || !Files.isRegularFile(file)) throw new IOException("无效文件 " + n);
                return Files.newInputStream(file);
            }, texture);
        }
        if (isCompiled(dir)) return CompiledModel.load(dir, texture);
        try (ZipFile zip = new ZipFile(dir.toFile())) {
            String index = zip.getEntry("ysm.json") != null ? "ysm.json" : zip.stream()
                    .map(e -> e.getName()).filter(n -> n.matches("[^/]+/ysm\\.json"))
                    .findFirst().orElseThrow(() -> new IOException("ZIP 中找不到 ysm.json"));
            String prefix = index.substring(0, index.length() - "ysm.json".length());
            return read(n -> {
                var entry = zip.getEntry(prefix + n);
                return entry == null ? null : zip.getInputStream(entry);
            }, texture);
        }
    }

    private static ModelPack read(Source source, int texture) throws IOException {
        JsonObject manifest = JsonParser.parseString(new String(source.read("ysm.json", 2), StandardCharsets.UTF_8)).getAsJsonObject();
        JsonObject props = manifest.has("properties") ? manifest.getAsJsonObject("properties") : new JsonObject();
        JsonObject player = manifest.getAsJsonObject("files").getAsJsonObject("player");
        var geo = BedrockParser.parseGeometry(source.read(player.getAsJsonObject("model").get("main").getAsString(), 12), 1);
        if (!(geo.textureWidth > 0 && geo.textureHeight > 0)) throw new IOException("无效 UV 尺寸");
        JsonElement textures = player.get("texture");
        List<String> names = new ArrayList<>();
        for (JsonElement t : textures.isJsonArray() ? textures.getAsJsonArray().asList() : List.of(textures))
            names.add((t.isJsonObject() ? t.getAsJsonObject().get("uv") : t).getAsString());
        if (texture == 0 && props.has("default_texture")) {
            String preferred = props.get("default_texture").getAsString();
            for (int i = 0; i < names.size(); i++)
                if (names.get(i).endsWith("/" + preferred + ".png")) texture = i + 1;
        }
        if (texture < 0 || texture > names.size() || names.isEmpty()) throw new IOException("贴图序号范围 1–" + names.size());
        byte[] png = source.read(names.get(Math.max(texture, 1) - 1), 32);
        validatePng(png);

        RawAnimationFile anim = new RawAnimationFile();
        JsonObject animObj = player.has("animation") && player.get("animation").isJsonObject()
                ? player.getAsJsonObject("animation") : null;
        if (animObj != null && animObj.has("main")) {
            String path = animObj.get("main").getAsString();
            anim = BedrockParser.parseAnimations(source.read(path, 16));
        }
        RawGeometry armGeo = null;
        JsonObject modelObj = player.getAsJsonObject("model");
        if (modelObj.has("arm") && modelObj.get("arm").isJsonPrimitive() && modelObj.get("arm").getAsJsonPrimitive().isString()) {
            try {
                armGeo = BedrockParser.parseGeometry(source.read(modelObj.get("arm").getAsString(), 12), 2);
            } catch (FileNotFoundException ignored) {
                // Optional first-person arm mesh.
            }
        }
        RawAnimationFile fpArmAnim = new RawAnimationFile();
        if (animObj != null) {
            String fpKey = animObj.has("fp_arm") ? "fp_arm" : animObj.has("fp.arm") ? "fp.arm" : null;
            if (fpKey != null && animObj.get(fpKey).isJsonPrimitive() && animObj.get(fpKey).getAsJsonPrimitive().isString()) {
                try {
                    fpArmAnim = BedrockParser.parseAnimations(source.read(animObj.get(fpKey).getAsString(), 16));
                } catch (FileNotFoundException ignored) {
                    // Optional first-person arm animations.
                }
            }
        }
        var armJoints = bakeOptional(armGeo, fpArmAnim, CompiledModel.Profile.DEFAULT, false);
        return new ModelPack(bake(geo, anim), scale(props, "width_scale"), scale(props, "height_scale"),
                anim.animations, png, null, Math.max(texture, 1), names.size(), false, null,
                armJoints, fpArmAnim.animations, true, 1f);
    }

    static void validatePng(byte[] png) throws IOException {
        var header = java.nio.ByteBuffer.wrap(png);
        if (png.length < 24 || header.getLong() != 0x89504e470d0a1a0aL || header.getInt(12) != 0x49484452
                || header.getInt(16) <= 0 || header.getInt(20) <= 0 || header.getInt(16) > 4096 || header.getInt(20) > 4096)
            throw new IOException("需要不超过 4096×4096 的 PNG 贴图");
    }

    private static float scale(JsonObject props, String key) throws IOException {
        float scale = props.has(key) ? props.get(key).getAsFloat() : .7f;
        if (!(scale > 0 && scale <= 16)) throw new IOException("无效比例 " + key);
        return scale;
    }

    // Resolve once at load time. Out-of-order parents are valid in Bedrock models.
    static List<Joint> bake(RawGeometry geo, RawAnimationFile anim) throws IOException {
        return bake(geo, anim, CompiledModel.Profile.DEFAULT);
    }

    static List<Joint> bake(RawGeometry geo, RawAnimationFile anim, CompiledModel.Profile profile) throws IOException {
        return bake(geo, anim, profile, false);
    }

    static List<Joint> bake(RawGeometry geo, RawAnimationFile anim, CompiledModel.Profile profile, boolean animated) throws IOException {
        return bake(geo, anim, profile, animated, true);
    }

    static List<Joint> bakeOptional(RawGeometry geo, RawAnimationFile anim, CompiledModel.Profile profile, boolean animated) throws IOException {
        if (geo == null || geo.bones.isEmpty()) return List.of();
        return bake(geo, anim, profile, animated, false);
    }

    private static List<Joint> bake(RawGeometry geo, RawAnimationFile anim, CompiledModel.Profile profile,
                                    boolean animated, boolean requireFaces) throws IOException {
        Map<String, RawBone> pending = new LinkedHashMap<>();
        Map<String, Integer> indices = new HashMap<>();
        Map<String, Map<String, RawBoneAnimation>> tracks = new HashMap<>();
        for (RawBone b : geo.bones)
            if (b.name.isEmpty() || pending.put(b.name, b) != null) throw new IOException("空白或重复骨骼 " + b.name);
        for (RawAnimation clip : anim.animations.values())
            for (RawBoneAnimation channel : clip.boneAnimations)
                tracks.computeIfAbsent(channel.boneName, k -> new HashMap<>()).put(clip.name, channel);
        List<Joint> result = new ArrayList<>();
        int faces = 0;
        while (!pending.isEmpty()) {
            int before = pending.size();
            for (var it = pending.values().iterator(); it.hasNext();) {
                RawBone bone = it.next();
                if (!bone.parentName.isEmpty() && !indices.containsKey(bone.parentName)) continue;
                int parent = indices.getOrDefault(bone.parentName, -1);
                // Propagate a hidden ancestor through out-of-order bones without keeping its mesh alive.
                if (parent == -2 || !animated && profile.hidden().contains(bone.name)) {
                    indices.put(bone.name, -2);
                    it.remove();
                    continue;
                }
                var mesh = bone.cubes.stream().flatMap(c -> c.faces.stream()).toList();
                faces += mesh.size();
                indices.put(bone.name, result.size());
                result.add(new Joint(bone, profile.aliases().getOrDefault(bone.name, bone.name), parent, mesh,
                        tracks.getOrDefault(bone.name, Map.of())));
                it.remove();
            }
            if (before == pending.size()) throw new IOException("骨骼存在循环或缺少父节点 " + pending.keySet().iterator().next());
        }
        if (faces == 0) {
            if (requireFaces) throw new IOException("主模型没有可渲染的面");
            return List.of();
        }
        return List.copyOf(result);
    }
}
