package rip.ysm.sync26;

import java.util.*;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** C2S has no player identifier. Only the server can bind a snapshot to a UUID. */
public final class SyncPackets {
    private SyncPackets() {}

    public record Publish(boolean enabled, ModelState state) implements CustomPacketPayload {
        public static final Type<Publish> TYPE = new Type<>(Identifier.fromNamespaceAndPath("yes_steve_model", "publish_v1"));
        public static final StreamCodec<FriendlyByteBuf, Publish> CODEC = StreamCodec.ofMember(
                Publish::encode, b -> b.readBoolean() ? new Publish(true, read(b)) : new Publish(false, ModelState.VANILLA));
        private void encode(FriendlyByteBuf out) {
            out.writeBoolean(enabled);
            if (enabled) write(out, state);
        }
        @Override public Type<Publish> type() { return TYPE; }
    }

    public record View(UUID player, ModelState state) implements CustomPacketPayload {
        public static final Type<View> TYPE = new Type<>(Identifier.fromNamespaceAndPath("yes_steve_model", "view_v1"));
        public static final StreamCodec<FriendlyByteBuf, View> CODEC = StreamCodec.ofMember(
                View::encode, b -> new View(b.readUUID(), read(b)));
        private void encode(FriendlyByteBuf out) {
            out.writeUUID(player);
            write(out, state);
        }
        @Override public Type<View> type() { return TYPE; }
    }

    private static void write(FriendlyByteBuf out, ModelState value) {
        out.writeUtf(value.model(), 64);
        if (value.model().isEmpty()) return;
        out.writeVarInt(value.texture());
        out.writeVarInt(value.revision());
        out.writeVarInt(value.sequence());
        out.writeVarInt(value.action());
        out.writeVarInt(value.age());
        writeFields(out, value.options());
        writeFields(out, value.variables());
    }

    private static ModelState read(FriendlyByteBuf in) {
        String key = in.readUtf(64);
        return key.isEmpty() ? ModelState.VANILLA : new ModelState(key, in.readVarInt(), in.readVarInt(),
                in.readVarInt(), in.readVarInt(), in.readVarInt(), readFields(in), readFields(in));
    }

    private static void writeFields(FriendlyByteBuf out, Map<Integer, Float> values) {
        out.writeByte(values.size());
        values.forEach((key, value) -> {
            out.writeVarInt(key);
            out.writeFloat(value);
        });
    }

    private static Map<Integer, Float> readFields(FriendlyByteBuf in) {
        int count = in.readUnsignedByte();
        if (count > ModelState.MAX_FIELDS) throw new IllegalArgumentException("Model field limit");
        if (count == 0) return Map.of();
        Map<Integer, Float> values = new LinkedHashMap<>();
        for (int i = 0; i < count; i++)
            if (values.put(in.readVarInt(), in.readFloat()) != null) throw new IllegalArgumentException("Duplicate field");
        return values;
    }
}
