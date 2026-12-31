package rip.ysm.client26;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import com.mojang.logging.LogUtils;

/** Only files explicitly installed in the local custom folder are eligible. Built on a worker thread. */
record ModelCatalog(Map<String,String> keys, Map<String,String> names, Set<String> missingCaches) {
    static final ModelCatalog EMPTY = new ModelCatalog(Map.of("default", "default"), Map.of("default", "default"), Set.of());

    static ModelCatalog scan(Path root, BooleanSupplier cancelled) {
        var keys = new LinkedHashMap<>(EMPTY.keys);
        var names = new LinkedHashMap<>(EMPTY.names);
        var missingCaches = new HashSet<String>();
        try {
            for (String name : ModelPack.list(root)) {
                if (cancelled.getAsBoolean()) return EMPTY;
                if (name.equals("default")) continue;
                try {
                    String key = key(root, name);
                    Path file = root.resolve(name);
                    if (ModelPack.isCompiled(file) && Files.isRegularFile(file) && !CompiledModel.hasGeometry(file, key)) {
                        missingCaches.add(key);
                        continue;
                    }
                    keys.put(name, key);
                    names.putIfAbsent(key, name);
                } catch (IOException | RuntimeException e) {
                    LogUtils.getLogger().warn("Skipping unreadable local model in OpenYSM sync catalog: {}", name);
                }
            }
        } catch (IOException e) {
            LogUtils.getLogger().warn("Cannot scan local OpenYSM sync catalog", e);
        }
        missingCaches.removeAll(names.keySet());
        return new ModelCatalog(Map.copyOf(keys), Map.copyOf(names), Set.copyOf(missingCaches));
    }

    static String key(Path root, String localName) throws IOException {
        if (localName.equals("default")) return localName;
        Path file = root.resolve(localName);
        if (Files.isSymbolicLink(file) || !file.toRealPath().startsWith(root.toRealPath()))
            throw new IOException("Model outside local catalog");
        if (Files.isRegularFile(file)) return CompiledModel.contentKey(file);
        // For an unpacked model hash only the assets the renderer uses. Ignore unrelated files.
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        Path dir = file.toRealPath();
        Path manifest = resource(dir, "ysm.json", 2);
        byte[] bytes = Files.readAllBytes(manifest);
        digest.update(bytes);
        var player = JsonParser.parseString(new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                .getAsJsonObject().getAsJsonObject("files").getAsJsonObject("player");
        Set<Path> resources = new LinkedHashSet<>();
        JsonObject modelObj = player.getAsJsonObject("model");
        resources.add(resource(dir, modelObj.get("main").getAsString(), 12));
        JsonElement textures = player.get("texture");
        for (JsonElement entry : textures.isJsonArray() ? textures.getAsJsonArray().asList() : List.of(textures)) {
            var path = entry.isJsonObject() ? entry.getAsJsonObject().get("uv") : entry;
            resources.add(resource(dir, path.getAsString(), 32));
            if (resources.size() > 1025) throw new IOException("Too many textures");
        }
        JsonObject animObj = player.has("animation") && player.get("animation").isJsonObject()
                ? player.getAsJsonObject("animation") : null;
        if (animObj != null && animObj.has("main"))
            resources.add(resource(dir, animObj.get("main").getAsString(), 16));
        if (modelObj.has("arm") && modelObj.get("arm").isJsonPrimitive() && modelObj.get("arm").getAsJsonPrimitive().isString()) {
            Path arm = optionalResource(dir, modelObj.get("arm").getAsString(), 12);
            if (arm != null) resources.add(arm);
        }
        if (animObj != null) {
            String fpKey = animObj.has("fp_arm") ? "fp_arm" : animObj.has("fp.arm") ? "fp.arm" : null;
            if (fpKey != null && animObj.get(fpKey).isJsonPrimitive() && animObj.get(fpKey).getAsJsonPrimitive().isString()) {
                Path fpAnim = optionalResource(dir, animObj.get(fpKey).getAsString(), 16);
                if (fpAnim != null) resources.add(fpAnim);
            }
        }
        for (Path item : resources) {
            digest.update(java.nio.ByteBuffer.allocate(Long.BYTES).putLong(Files.size(item)).array());
            try (var stream = new DigestInputStream(Files.newInputStream(item), digest)) {
                stream.transferTo(OutputStream.nullOutputStream());
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static Path optionalResource(Path dir, String key, int maxMiB) throws IOException {
        if (key.isBlank() || key.contains(":") || key.contains("\\") || key.startsWith("/")
                || Arrays.asList(key.split("/")).contains("..")) throw new IOException("Invalid asset path");
        Path candidate = dir.resolve(key);
        if (Files.notExists(candidate, LinkOption.NOFOLLOW_LINKS)) return null;
        Path asset = candidate.toRealPath();
        if (!asset.startsWith(dir) || !Files.isRegularFile(asset) || Files.size(asset) > ((long) maxMiB << 20))
            throw new IOException("Invalid model asset");
        return asset;
    }

    private static Path resource(Path dir, String key, int maxMiB) throws IOException {
        if (key.isBlank() || key.contains(":") || key.contains("\\") || key.startsWith("/")
                || Arrays.asList(key.split("/")).contains("..")) throw new IOException("Invalid asset path");
        Path asset = dir.resolve(key).toRealPath();
        if (!asset.startsWith(dir) || !Files.isRegularFile(asset) || Files.size(asset) > ((long) maxMiB << 20))
            throw new IOException("Invalid model asset");
        return asset;
    }
}
