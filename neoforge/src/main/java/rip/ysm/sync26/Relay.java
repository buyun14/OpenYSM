package rip.ysm.sync26;

import com.mojang.logging.LogUtils;
import java.util.*;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;
import rip.ysm.sync26.SyncPackets.*;

/** Server-thread-only state. No client renderer, native code or model files on the dedicated server. */
@Mod("yes_steve_model")
public final class Relay {
    private static final Logger LOG = LogUtils.getLogger();
    private final Map<UUID, Session> sessions = new HashMap<>();

    public Relay(IEventBus modBus) {
        modBus.addListener((RegisterPayloadHandlersEvent event) -> {
            var registrar = event.registrar("1").optional();
            registrar.playToServer(Publish.TYPE, Publish.CODEC, this::receive);
            registrar.playToClient(View.TYPE, View.CODEC);
        });
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::startTracking);
        bus.addListener(this::stopTracking);
        bus.addListener(this::logout);
        bus.addListener(this::flush);
        bus.addListener((ServerStoppedEvent event) -> sessions.clear());
        LOG.info("OpenYSM 26.3 optional model sync ready");
    }

    private static final class Session {
        private Publish pending;
        private boolean enabled;
        private ModelState state = ModelState.VANILLA;
        private int receivedAt, sentAt, nextUpdate, nextSubscribe;

        ModelState current(int now) {
            return state.advanced(now - sentAt);
        }
    }

    private static int now(ServerPlayer player) {
        return player.level().getServer().getTickCount();
    }

    private void receive(Publish update, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player) || !player.connection.hasChannel(View.TYPE)) return;
        if (!update.enabled()) {
            Session session = sessions.get(player.getUUID());
            if (session == null) return;
            // Never coalesce a privacy change away if the player toggles back on in the same tick.
            session.pending = null;
            session.enabled = false;
            if (!session.state.model().isEmpty()) {
                session.state = ModelState.VANILLA;
                broadcast(player, session.state);
            }
            return;
        }
        Session session = sessions.computeIfAbsent(player.getUUID(), ignored -> new Session());
        // At most one pending update per connection, even while rapidly changing settings.
        session.pending = update;
        session.receivedAt = now(player);
    }

    private boolean watching(ServerPlayer viewer) {
        Session session = sessions.get(viewer.getUUID());
        return session != null && session.enabled && viewer.connection.hasChannel(View.TYPE);
    }

    private void sendCurrent(ServerPlayer viewer, ServerPlayer subject) {
        Session session = sessions.get(subject.getUUID());
        if (subject != viewer && session != null && session.enabled && !session.state.model().isEmpty()
                && watching(viewer))
            PacketDistributor.sendToPlayer(viewer, new View(subject.getUUID(), session.current(now(subject))));
    }

    private void broadcast(ServerPlayer subject, ModelState value) {
        View update = new View(subject.getUUID(), value);
        for (var watcher : subject.level().getChunkSource().chunkMap.getPlayersWatching(subject)) {
            if (watcher != subject && watching(watcher)) PacketDistributor.sendToPlayer(watcher, update);
        }
    }

    private void flush(ServerTickEvent.Post event) {
        int tick = event.getServer().getTickCount();
        for (var entry : sessions.entrySet()) {
            Session session = entry.getValue();
            Publish update = session.pending;
            if (update == null) continue;
            boolean subscribe = !session.enabled;
            if (tick - session.nextUpdate < 0 || subscribe && tick - session.nextSubscribe < 0)
                continue;
            session.pending = null;
            ServerPlayer player = event.getServer().getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            session.nextUpdate = tick + 2;
            session.enabled = true;
            if (subscribe) {
                session.nextSubscribe = tick + 20;
                player.level().getChunkSource().chunkMap.forEachEntityTrackedBy(player, entity -> {
                    if (entity instanceof ServerPlayer subject) sendCurrent(player, subject);
                });
            }
            ModelState next = update.state();
            if (!next.sameControls(session.state)) {
                session.state = next;
                session.sentAt = session.receivedAt;
                broadcast(player, session.current(tick));
            }
        }
    }

    private void startTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer viewer && event.getTarget() instanceof ServerPlayer subject)
            sendCurrent(viewer, subject);
    }

    private void stopTracking(PlayerEvent.StopTracking event) {
        if (event.getEntity() instanceof ServerPlayer viewer && event.getTarget() instanceof ServerPlayer subject
                && sessions.containsKey(subject.getUUID()) && watching(viewer))
            PacketDistributor.sendToPlayer(viewer, new View(subject.getUUID(), ModelState.VANILLA));
    }

    private void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Session session = sessions.remove(player.getUUID());
            if (session != null && session.enabled) broadcast(player, ModelState.VANILLA);
        }
    }
}
