package rip.ysm.client26;

import com.google.gson.Gson;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent;
import org.slf4j.Logger;
import rip.ysm.sync26.ModelState;
import rip.ysm.sync26.SyncPackets.*;

/** All state except disk reads, image decoding and catalog construction belongs to the client thread. */
final class ClientSync {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson JSON = new Gson();
    private static final int MAX_VISIBLE = 8, MAX_PEERS = 256;
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("OpenYSM-remote-loader").daemon().factory());
    private final Path root, config;
    private final Set<String> trusted = new TreeSet<>();
    private final Map<UUID, Peer> peers = new HashMap<>();
    private ModelCatalog catalog = ModelCatalog.EMPTY;
    private boolean enabled, scanning, loading;
    private volatile long catalogTicket;
    private int tick;
    private ModelState sent;
    private String address = "";

    ClientSync(IEventBus bus, Path root, Path config) {
        this.root = root;
        this.config = config;
        bus.addListener((RegisterClientPayloadHandlersEvent event) -> event.register(View.TYPE, (packet, context) -> {
            if (context.listener() == Minecraft.getInstance().getConnection()) receive(packet);
        }));
    }

    boolean available() {
        var mc = Minecraft.getInstance();
        var connection = mc.getConnection();
        if (connection == null || mc.player == null) return false;
        if (mc.getSingleplayerServer() != null && !mc.getSingleplayerServer().isPublished()) return false;
        return connection.hasChannel(Publish.TYPE) && connection.hasChannel(View.TYPE);
    }

    void login() {
        logout();
        var connection = Minecraft.getInstance().getConnection();
        if (connection != null && connection.getServerData() != null)
            address = connection.getServerData().ip.strip().toLowerCase(Locale.ROOT);
        trusted.clear();
        if (Files.isRegularFile(config)) {
            try {
                var entries = JSON.fromJson(Files.readString(config), String[].class);
                if (entries != null) for (var item : entries) if (item != null && !item.isEmpty()) trusted.add(item);
            } catch (IOException | RuntimeException ex) {
                LOG.warn("Cannot read OpenYSM server preferences", ex);
            }
        }
        if (trusted.contains(address) && available()) start();
        LOG.info("OpenYSM multiplayer channel={} enabled={}", available(), enabled);
    }

    void logout() {
        ++catalogTicket;
        tick = 0;
        address = "";
        enabled = scanning = false;
        catalog = ModelCatalog.EMPTY;
        sent = null;
        clear();
    }

    private void clear() {
        for (var peer : peers.values()) peer.release();
        peers.clear();
    }

    boolean enabled() { return enabled; }

    String status() {
        if (!available()) return "当前连接没有可用的同步通道，仅本地显示";
        if (!enabled) return "当前服务器未开启个人同步。输入 /openysm sync on 启用，双方需在本地安装同款模型";
        if (scanning) return "正在检查本地模型";
        long ready = peers.values().stream().filter(p -> p.avatar != null).count();
        long missing = peers.values().stream().filter(p -> !catalog.names().containsKey(p.state.model())).count();
        long cache = peers.values().stream().filter(p -> catalog.missingCaches().contains(p.state.model())).count();
        long failed = peers.values().stream().filter(p -> p.failed && catalog.names().containsKey(p.state.model())).count();
        String status = "已开启同步，已载入 " + ready + " 位玩家，本地缺少 " + missing + " 位玩家的模型";
        if (cache > 0) status += "（其中 " + cache + " 位缺少 .oyc 缓存，请补齐 compiled 目录）";
        if (failed > 0) status += "，另有 " + failed + " 位加载失败，请检查日志";
        if (missing + failed > 0) status += "。补齐文件后执行 /openysm sync refresh";
        return status;
    }

    private void start() {
        enabled = true;
        sent = null;
        scan();
    }

    String enable(boolean value) {
        if (value && !available()) return status();
        if (value == enabled) return status();
        if (value) start();
        else {
            if (available()) ClientPacketDistributor.sendToServer(new Publish(false, ModelState.VANILLA));
            clear();
            ++catalogTicket;
            enabled = scanning = false;
            sent = null;
            catalog = ModelCatalog.EMPTY;
        }
        LOG.info("OpenYSM multiplayer enabled={}", enabled);
        if (!address.isEmpty()) {
            if (value) trusted.add(address);
            else trusted.remove(address);
            try {
                Files.createDirectories(config.getParent());
                Files.writeString(config, JSON.toJson(trusted));
            } catch (IOException ex) {
                LOG.warn("Cannot save OpenYSM server preferences", ex);
                return "本次同步" + (value ? "已开启" : "已关闭") + "，但未能保存服务器设置";
            }
        }
        return value ? "已开启本服同步。仅发送模型标识与显示状态，不传模型文件" : "已关闭本服同步，保留本地显示";
    }

    String refresh() {
        if (!enabled) return status();
        for (var peer : peers.values()) peer.release();
        scan();
        return "正在重新匹配本地模型";
    }

    void selected(String name, boolean reload) {
        if (enabled && !scanning && (reload || !catalog.keys().containsKey(name))) scan();
    }

    private void scan() {
        long ticket = ++catalogTicket;
        scanning = true;
        WORKER.execute(() -> {
            var next = ModelCatalog.scan(root, () -> ticket != catalogTicket);
            Minecraft.getInstance().execute(() -> {
                if (ticket != catalogTicket) return;
                catalog = next;
                scanning = false;
                LOG.info("OpenYSM local sync catalog ready, {} models", catalog.keys().size());
            });
        });
    }

    private static final class Peer {
        final Identifier texture;
        ModelState state;
        Avatar avatar;
        int at, nextAttempt;
        boolean wanted, failed;

        Peer(UUID id) {
            texture = Identifier.fromNamespaceAndPath("yes_steve_model", "remote/" + id);
        }

        void release() {
            if (avatar != null) Minecraft.getInstance().getTextureManager().release(texture);
            avatar = null;
            wanted = false;
            nextAttempt = 0;
            failed = false;
        }
    }

    Avatar avatar(UUID id) {
        Peer peer = peers.get(id);
        if (peer == null || peer.avatar == null) return null;
        // Rendering can be suspended while still tracking the player. Use the age at
        // the next draw, including time spent off screen and loading the local model.
        peer.avatar.receive(peer.state, tick - peer.at);
        return peer.avatar;
    }

    private void receive(View packet) {
        var player = Minecraft.getInstance().player;
        UUID id = packet.player();
        if (!enabled || player == null || id.equals(player.getUUID())) return;
        ModelState next = packet.state();
        if (next.model().isEmpty()) {
            Peer peer = peers.remove(id);
            if (peer != null) {
                peer.release();
                LOG.info("OpenYSM peer removed {}", id);
            }
            return;
        }
        if (!peers.containsKey(id) && peers.size() >= MAX_PEERS) return;
        Peer peer = peers.computeIfAbsent(id, Peer::new);
        if (peer.state != null && !sameAsset(next, peer.state)) peer.release();
        peer.state = next;
        peer.at = tick;
    }

    private static boolean sameAsset(ModelState a, ModelState b) {
        return a.model().equals(b.model()) && a.texture() == b.texture();
    }

    void tick(Avatar local, String selected, int revision) {
        if (!enabled) return;
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        if (!available()) return;
        tick++;
        if (local != null) local.advanceUnseen(mc.player);
        if ((tick & 1) != 0 && sent != null) return;
        String key = catalog.keys().get(selected);
        ModelState value = local == null || key == null ? ModelState.VANILLA : local.snapshot(key, revision);
        if (!value.sameControls(sent)) {
            ClientPacketDistributor.sendToServer(new Publish(true, value));
            sent = value;
        }
        if (peers.isEmpty() || scanning) return;
        // The server only relays tracked players. Independently restrict resource usage on the receiver.
        for (Peer peer : peers.values()) peer.wanted = false;
        var nearby = new ArrayList<AbstractClientPlayer>();
        for (var player : mc.level.players()) {
            Peer peer = peers.get(player.getUUID());
            if (peer != null && player.distanceToSqr(mc.player) <= 64 * 64
                    && catalog.names().containsKey(peer.state.model())) nearby.add(player);
        }
        nearby.sort(Comparator.comparingDouble(p -> p.distanceToSqr(mc.player)));
        for (int i = 0; i < Math.min(nearby.size(), MAX_VISIBLE); i++) {
            var id = nearby.get(i).getUUID();
            Peer peer = peers.get(id);
            peer.wanted = true;
            if (!loading && peer.avatar == null && tick >= peer.nextAttempt) load(peer, id);
        }
        for (var peer : peers.values()) if (!peer.wanted && peer.avatar != null) peer.release();
    }

    private void load(Peer peer, UUID id) {
        String name = catalog.names().get(peer.state.model());
        ModelState requested = peer.state;
        long ticket = catalogTicket;
        peer.nextAttempt = tick + 8;
        loading = true;
        WORKER.execute(() -> {
            NativeImage png = null;
            try {
                if (!ModelCatalog.key(root, name).equals(requested.model())) throw new IOException("Local model changed");
                ModelPack pack = ModelPack.load(root, name, requested.texture());
                png = OpenYsm.decode(pack);
                boolean translucent = OpenYsm.hasPartialAlpha(png);
                NativeImage image = png;
                Minecraft.getInstance().execute(() -> {
                    loading = false;
                    if (ticket != catalogTicket || peers.get(id) != peer || !peer.wanted || !sameAsset(peer.state, requested)) {
                        image.close();
                        return;
                    }
                    try {
                        var ready = new Avatar(pack, peer.texture, translucent);
                        var texture = new DynamicTexture(() -> "OpenYSM remote player", image);
                        Minecraft.getInstance().getTextureManager().register(peer.texture, texture);
                        peer.avatar = ready;
                        peer.failed = false;
                        LOG.info("OpenYSM peer ready {} model={} texture={} bones={}", id, name,
                                requested.texture(), pack.joints().size());
                    } catch (RuntimeException ex) {
                        image.close();
                        failed(peer, id, requested, ticket, ex);
                    }
                });
            } catch (IOException | RuntimeException ex) {
                if (png != null) png.close();
                Minecraft.getInstance().execute(() -> {
                    loading = false;
                    failed(peer, id, requested, ticket, ex);
                });
            }
        });
    }

    private void failed(Peer peer, UUID id, ModelState requested, long ticket, Exception ex) {
        if (ticket == catalogTicket && peer == peers.get(id) && sameAsset(peer.state, requested)) {
            peer.failed = true;
            peer.nextAttempt = tick + 20 * 30;
            LOG.warn("OpenYSM could not display peer {}, keeping vanilla", id, ex);
        }
    }
}
