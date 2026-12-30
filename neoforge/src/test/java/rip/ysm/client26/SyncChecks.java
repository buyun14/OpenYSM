package rip.ysm.client26;

import io.netty.buffer.Unpooled;
import java.util.*;
import net.minecraft.network.FriendlyByteBuf;
import rip.ysm.sync26.ModelState;
import rip.ysm.sync26.SyncPackets.*;

final class SyncChecks {
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("OpenYSM sync check failed");
    }

    private static void invalid(Runnable test) {
        try { test.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("Unsafe sync data accepted");
    }

    static void packets() {
        var key = "ca".repeat(32);
        var state = new ModelState(key, 3, 10, 8, 2, 24, Map.of(7, 1f), Map.of(10, -32.5f));
        var later = state.advanced(13);
        require(later.age() == 37 && later.sameControls(state));
        require(later.advanced(Integer.MAX_VALUE).age() == ModelState.MAX_AGE);
        require(!ModelState.VANILLA.sameControls(state) && !state.sameControls(null));
        invalid(() -> new ModelState("../local", 1, 0, 0, 0, 0, Map.of(), Map.of()));
        invalid(() -> new ModelState(key, 0, 0, 0, 0, 0, Map.of(), Map.of()));
        invalid(() -> new ModelState(key, 1, 0, 0, 0, 0, Map.of(), Map.of(0, 1f)));
        invalid(() -> new ModelState(key, 1, 0, 0, 0, 0, Map.of(1, Float.NaN), Map.of()));
        invalid(() -> new ModelState(key, 1, 0, 0, 1, -10, Map.of(), Map.of()));
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            for (var packet : List.of(new Publish(false, ModelState.VANILLA), new Publish(true, ModelState.VANILLA),
                                       new Publish(true, state))) {
                Publish.CODEC.encode(buf, packet);
                require(Publish.CODEC.decode(buf).equals(packet) && !buf.isReadable());
            }
            var view = new View(UUID.randomUUID(), later);
            View.CODEC.encode(buf, view);
            require(View.CODEC.decode(buf).equals(view) && !buf.isReadable());
            buf.writeBoolean(true);
            buf.writeUtf("default");
            for (int n : new int[] {1, 0, 0, 0, 0}) buf.writeVarInt(n);
            buf.writeByte(ModelState.MAX_FIELDS + 1);
            invalid(() -> Publish.CODEC.decode(buf));
        } finally {
            buf.release();
        }
        System.out.println("OpenYSM sync checks passed: packet round trips, clock, bounds and invalid input.");
    }
}
