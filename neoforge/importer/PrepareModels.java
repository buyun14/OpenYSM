import com.elfmcys.quickbuf.ProtoSource;
import com.elfmcys.ysm.format.legacy.LegacyContainerHeader;
import com.elfmcys.ysm.format.parser.DefaultAnimationFilter;
import com.elfmcys.ysm.format.schema.file.FileChunkDataSource;
import com.elfmcys.ysm.format.schema.model.ModelFileView;
import com.elfmcys.ysm.model.catalog.RawModelImporter;
import com.elfmcys.ysm.natives.NativeRuntime;
import com.elfmcys.ysm.natives.legacy.LegacyModelImporter;
import com.elfmcys.ysm.proto.mixel.asset.model.ModelDataProto;
import com.elfmcys.ysm.proto.mixel.asset.model.data.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteOrder;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Offline adapter for the official 3.0 snap2 public importer and ModelFileView.
 * The portable backup is the official MXC. OYC v1 holds the base render data,
 * and the optional OYA sidecar adds player animations. Neither includes audio.
 */
public final class PrepareModels {
    private static final Set<String> CLIPS = Set.of("idle", "walk", "run", "sneak", "sneaking", "sit");
    private static final int OYC_V1 = 0x4f594301;
    private static final int OYC_V2 = 0x4f594302;

    public static void main(String[] args) throws Exception {
        Path input = Path.of(args[0]).toRealPath(), output = Path.of(args[1]).toRealPath();
        if (output.equals(input) || output.startsWith(input)) throw new IOException("Use a separate output folder");
        NativeRuntime.load(args[2]);
        NativeRuntime.initialize(new NativeRuntime.JavaConfig(4));
        ImageIO.setUseCache(false);
        int failures = 0;
        try (var stream = Files.list(input)) {
            var sources = stream.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).matches(".+\\.(ysm|mxc)"))
                    .sorted().toList();
            if (sources.isEmpty()) throw new IOException("No .ysm or .mxc files");
            for (Path p : sources) {
                try {
                    prepare(p, output);
                } catch (Exception e) {
                    System.err.println("Failed: " + p.getFileName());
                    e.printStackTrace();
                    failures++;
                }
            }
        }
        if (failures > 0) throw new IOException("Failed imports: " + failures);
    }

    private static String hash(Path file) throws Exception {
        try (var in = Files.newInputStream(file)) {
            return hash(in);
        }
    }

    private static String hash(InputStream in) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        new DigestInputStream(in, digest).transferTo(OutputStream.nullOutputStream());
        return HexFormat.of().formatHex(digest.digest());
    }

    // Verify the version, source binding and gzip checksum. Compare only the render data,
    // since a .ysm and its .mxc backup have different source hashes.
    private static String payloadHash(Path cache, String key) throws Exception {
        return payloadHash(cache, key, OYC_V1, OYC_V2);
    }

    private static String payloadHash(Path cache, String key, int... magics) throws Exception {
        try (var raw = Files.newInputStream(cache);
             var in = new DataInputStream(new GZIPInputStream(raw, 65536))) {
            int magic = in.readInt();
            boolean ok = false;
            for (int allowed : magics) if (magic == allowed) ok = true;
            if (!ok || !key.equals(in.readUTF()))
                throw new IOException("Incompatible cache, use a fresh output folder: " + cache);
            return hash(in);
        }
    }

    private static boolean existing(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Expected a regular file: " + path);
        return true;
    }

    private static void restoreProfile(Path source, Path compiled, String key) throws Exception {
        // Only associate a sibling backup with the original when both render caches match.
        Path target = compiled.resolve(key + ".json");
        if (existing(target) || !source.getParent().endsWith("mxc")) return;
        Path config = source.getParent().resolveSibling("config/yes_steve_model");
        String name = source.getFileName().toString();
        Path original = config.resolve("custom").resolve(name.substring(0, name.length() - 4) + ".ysm");
        if (!existing(original)) return;
        String originalKey = hash(original);
        Path profile = config.resolve("compiled").resolve(originalKey + ".json");
        Path cache = profile.resolveSibling(originalKey + ".oyc");
        if (existing(profile) && Files.size(profile) <= 512 * 1024 && existing(cache)
                && payloadHash(cache, originalKey).equals(payloadHash(compiled.resolve(key + ".oyc"), key))) {
            Files.copy(profile, target);
            System.out.println("Restored display settings for " + name);
        }
    }

    private static void prepare(Path source, Path output) throws Exception {
        String name = source.getFileName().toString();
        String key = hash(source);
        Path config = Files.createDirectories(output.resolve("config/yes_steve_model"));
        Path custom = Files.createDirectories(config.resolve("custom"));
        Path compiled = Files.createDirectories(config.resolve("compiled"));
        Path dest = custom.resolve(name);
        Path target = compiled.resolve(key + ".oyc");
        Path animations = compiled.resolve(key + ".oya");
        boolean legacy = name.toLowerCase(Locale.ROOT).endsWith(".ysm");
        Path archive = output.resolve("mxc");
        Path backup = archive.resolve(name.substring(0, name.length() - 4) + ".mxc");
        boolean copied = existing(dest);
        if (copied && !key.equals(hash(dest))) throw new IOException("Different file already present: " + dest);
        String previous = existing(target) ? payloadHash(target, key) : null;
        boolean hasAnimations = existing(animations);
        if (hasAnimations) {
            if (previous == null) throw new IOException("Unpaired animation cache: " + animations);
            payloadHash(animations, key, AnimWriter.MAGIC, AnimWriter.MAGIC_V2);
        }
        boolean archived = legacy && existing(backup);
        if (archived && (!copied || previous == null))
            throw new IOException("Unpaired backup, use a fresh output folder: " + backup);
        if (copied && hasAnimations && (!legacy || archived)) {
            if (!legacy) restoreProfile(source, compiled, key);
            System.out.println(name + " already imported");
            return;
        }
        // For upgrades, match the backup against the original OYC render data
        // before associating the new animation sidecar with the legacy source.
        Path staged = archived ? backup : source;
        boolean converting = legacy && !archived;
        if (converting) {
            Files.createDirectories(archive);
            var result = switch (LegacyContainerHeader.probe(source)) {
                case V1_RAW, V2_RAW -> {
                    var importer = new RawModelImporter(DefaultAnimationFilter.keepAll());
                    try (var captured = importer.capture(source)) {
                        yield importer.convert(captured, archive);
                    }
                }
                case V3_ENCRYPTED -> new LegacyModelImporter().stage(source, archive);
                default -> throw new IOException("Unsupported model version");
            };
            staged = result.stagedContainer();
        }
        Path cache = null, sidecar = null;
        try {
            cache = Files.createTempFile(compiled, "preparing-", ".tmp");
            try (var file = Files.newByteChannel(staged)) {
                var model = new ModelFileView(file);
                if (!model.supported()) throw new IOException("Unsupported MXC schema");
                var chunks = new FileChunkDataSource(staged);
                var data = model.getPlayer().readDefinition(() -> false, chunks);
                System.out.print(name + " ");
                List<String> textures;
                try (var out = compressed(cache)) {
                    textures = writeCache(chunks, model, data, key, out);
                }
                if (previous != null && !previous.equals(payloadHash(cache, key)))
                    throw new IOException("Different cache, use a fresh output folder: " + target);
                if (!hasAnimations) {
                    sidecar = Files.createTempFile(compiled, "animating-", ".tmp");
                    try (var out = compressed(sidecar)) {
                        new AnimWriter(out).write(model, chunks, data, key, textures);
                    }
                    if (Files.size(sidecar) > 64L << 20) throw new IOException("Animation cache exceeds 64 MiB");
                }
            }
            if (!key.equals(hash(source))) throw new IOException("Source changed during import");
            if (!copied) {
                Path copy = Files.createTempFile(custom, "copying-", ".tmp");
                try {
                    try (var out = Files.newOutputStream(copy)) { Files.copy(source, out); }
                    if (!key.equals(hash(copy))) throw new IOException("Source changed during copy");
                    Files.move(copy, dest);
                } finally {
                    Files.deleteIfExists(copy);
                }
            }
            if (previous == null) Files.move(cache, target);
            if (converting) Files.move(staged, backup);
            if (sidecar != null) Files.move(sidecar, animations);
            if (!legacy) restoreProfile(source, compiled, key);
        } finally {
            if (cache != null) Files.deleteIfExists(cache);
            if (sidecar != null) Files.deleteIfExists(sidecar);
            if (converting && !staged.equals(source)) Files.deleteIfExists(staged);
        }
    }

    private static DataOutputStream compressed(Path path) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(path), 65536)));
    }

    // Keep these limits in sync with the standalone game-side CompiledModel reader.
    private static int count(int value, int max, String field) throws IOException {
        if (value < 0 || value > max) throw new IOException("Invalid " + field + ": " + value + " (limit " + max + ")");
        return value;
    }

    private static float finite(float value) throws IOException {
        if (!Float.isFinite(value)) throw new IOException("Non-finite model value");
        return value;
    }

    private static int[] writeGeometry(GeoModelProto geo, DataOutputStream out, boolean allowEmpty) throws IOException {
        if (geo == null) {
            if (!allowEmpty) throw new IOException("Missing main geometry");
            out.writeInt(0);
            return new int[]{0, 0};
        }
        var cubes = CubesProto.parseFrom(ProtoSource.newInstance(geo.cubes())).cubesLegacy();
        out.writeInt(count(geo.bones().size(), 8192, "bones"));
        Map<String, String> parents = new HashMap<>();
        int first = 0, faces = 0;
        for (var bone : geo.bones()) {
            if (bone.name().isEmpty() || parents.put(bone.name(), bone.parent().orElse("")) != null)
                throw new IOException("Empty or duplicate bone: " + bone.name());
            out.writeUTF(bone.name());
            out.writeUTF(bone.parent().orElse(""));
            for (int i = 0; i < 3; i++) out.writeFloat(finite(bone.pivot().getFloat(i)));
            for (int i = 0; i < 3; i++) out.writeFloat(finite(bone.rotate().getFloat(i)));
            int end = first + count(bone.cubeCount().orElse(0), cubes.size() - first, "cubes");
            int boneFaces = 0;
            for (int i = first; i < end; i++)
                boneFaces += count(cubes.get(i).faceCount(), 180_000 - faces - boneFaces, "faces");
            out.writeInt(boneFaces);
            faces += boneFaces;
            while (first < end) {
                var cube = cubes.get(first++);
                for (int f = 0; f < cube.faceCount(); f++) {
                    for (int i = 0; i < 3; i++) out.writeFloat(finite(cube.normal().getFloat(f * 3 + i)));
                    for (int i = 4 * f; i < 4 * f + 4; i++) {
                        int pos = 3 * cube.posIndices().getInt(i), uv = 2 * cube.uvIndices().getInt(i);
                        for (int axis = 0; axis < 3; axis++) out.writeFloat(finite(cube.pos().getFloat(pos + axis)));
                        out.writeFloat(finite(cube.uv().getFloat(uv)));
                        out.writeFloat(finite(cube.uv().getFloat(uv + 1)));
                    }
                }
            }
        }
        if (first != cubes.size()) throw new IOException("Unexpected cube count");
        if (faces == 0 && !allowEmpty) throw new IOException("No drawable geometry");
        Set<String> checked = new HashSet<>();
        for (String name : parents.keySet()) {
            Set<String> chain = new HashSet<>();
            while (!name.isEmpty() && !checked.contains(name)) {
                if (!chain.add(name) || !parents.containsKey(name)) throw new IOException("Invalid parent chain: " + name);
                name = parents.get(name);
            }
            checked.addAll(chain);
        }
        return new int[]{geo.bones().size(), faces};
    }

    private static List<String> writeCache(FileChunkDataSource source, ModelFileView model, ModelDataProto data,
                                           String key, DataOutputStream out) throws Exception {
        var player = model.getPlayer();
        var geo = GeoModelProto.parseFrom(ProtoSource.newInstance(data.geoModels().get("main")));
        var settings = model.getMetadata().getPlayerSettings();
        if (!(settings.widthScale() > 0 && settings.widthScale() <= 16
                && settings.heightScale() > 0 && settings.heightScale() <= 16))
            throw new IOException("Invalid player scale");
        out.writeInt(OYC_V2);
        out.writeUTF(key);
        out.writeFloat(settings.widthScale());
        out.writeFloat(settings.heightScale());
        int[] stats = writeGeometry(geo, out, false);
        var main = data.animationFiles().get("main");
        List<AnimationProto> animations = main == null ? List.of() : main.animations().stream()
                .filter(a -> CLIPS.contains(a.name()) && !a.boneAnimations().isEmpty()).toList();
        out.writeInt(count(animations.size(), 32, "clips"));
        int tracksLeft = 32768, keysLeft = 300_000;
        for (var a : animations) {
            out.writeUTF(a.name());
            out.writeFloat(Float.isFinite(a.length()) ? a.length() / 20f : 0f);
            out.writeByte(switch (a.loopValue().orElse(0)) {
                case 2 -> 0;
                case 3 -> 3;
                default -> 1;
            });
            tracksLeft -= count(a.boneAnimations().size(), tracksLeft, "animation tracks");
            out.writeInt(a.boneAnimations().size());
            for (var bone : a.boneAnimations()) {
                keysLeft -= count(bone.rotation().size(), keysLeft, "rotation keys");
                keysLeft -= count(bone.position().size(), keysLeft, "position keys");
                keysLeft -= count(bone.scale().size(), keysLeft, "scale keys");
                out.writeUTF(bone.boneName());
                channel(out, bone.rotation(), 0);
                channel(out, bone.position(), 0);
                channel(out, bone.scale(), 1);
            }
        }

        var names = new ArrayList<>(player.getTextureNames());
        Collections.sort(names);
        var preferred = model.getMetadata().getSettings().defaultTexture().orElse("");
        if (names.remove(preferred)) names.add(0, preferred);
        if (names.isEmpty()) throw new IOException("No player textures");
        out.writeInt(count(names.size(), 64, "textures"));
        int pngBudget = 128 << 20;
        for (var name : names) {
            try (var uv = player.textureSources(source, name).uv(); var image = uv.open()) {
                int w = image.width(), h = image.height();
                if (w < 1 || h < 1 || w > 4096 || h > 4096) throw new IOException("Texture exceeds 4096");
                try (var storage = image.decodeToBuffer()) {
                    var pixels = storage.nio().order(ByteOrder.BIG_ENDIAN).asIntBuffer();
                    var buffer = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                    int[] row = new int[w];
                    for (int y = 0; y < h; y++) {
                        pixels.get(row);
                        for (int x = 0; x < w; x++) row[x] = Integer.rotateRight(row[x], 8);
                        buffer.setRGB(0, y, w, 1, row, 0, w);
                    }
                    var bytes = new ByteArrayOutputStream();
                    if (!ImageIO.write(buffer, "png", bytes)) throw new IOException("PNG writer missing");
                    pngBudget -= count(bytes.size(), Math.min(64 << 20, pngBudget), "PNG bytes");
                    out.writeInt(bytes.size());
                    bytes.writeTo(out);
                }
            }
        }
        var armBytes = data.geoModels().get("arm");
        var armGeo = armBytes == null ? null : GeoModelProto.parseFrom(ProtoSource.newInstance(armBytes));
        int[] armStats = writeGeometry(armGeo, out, true);
        System.out.printf("bones=%d faces=%d armBones=%d armFaces=%d tracks=%d textures=%s%n",
                stats[0], stats[1], armStats[0], armStats[1], animations.size(), names);
        return names;
    }

    private static void channel(DataOutputStream out, List<BoneKeyFrameProto> keys, float fallback) throws IOException {
        out.writeInt(keys.size());
        for (var key : keys) {
            out.writeFloat(finite(key.startTick() / 20f));
            out.writeByte(key.easingTypeValue() == 2 ? 2 : 0);
            out.writeBoolean(!key.post().isEmpty());
            vector(out, key.pre(), fallback);
            if (!key.post().isEmpty()) vector(out, key.post(), fallback);
        }
    }

    private static void vector(DataOutputStream out, List<ExpressionValueProto> vector, float fallback) throws IOException {
        for (int i = 0; i < 3; i++) {
            float n = fallback;
            if (!vector.isEmpty()) {
                var value = vector.get(Math.min(i, vector.size() - 1));
                if (value.hasNum()) n = value.num();
                else if (value.hasProgram()) {
                    try { n = Float.parseFloat(value.program().source().trim()); }
                    catch (NumberFormatException ignored) { /* no Molang evaluator in this client */ }
                }
            }
            out.writeFloat(Float.isFinite(n) ? n : fallback);
        }
    }
}
