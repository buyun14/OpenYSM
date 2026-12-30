import com.elfmcys.ysm.api.molang.MolangNames;
import com.elfmcys.ysm.expression.EncodedProgramMapper;
import com.elfmcys.ysm.internal.expression.semaweave.program.PortableProgramCodecs;
import com.elfmcys.ysm.internal.expression.semaweave.program.ProgramNode;
import com.elfmcys.ysm.proto.mixel.common.ProgramProto;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;

/** Lower validated portable expressions to a closed set of local animation operations.
 *  No generated classes, source text, host callbacks or executable assets enter the cache. */
final class ProgramWriter {
    private record Key(String format, ByteBuffer bytes) {}
    private final Map<Key, Integer> ids = new HashMap<>();
    private final List<byte[]> entries = new ArrayList<>();
    private int remaining = 32 << 20;
    private int remainingNodes = 750_000;
    private int nodes;

    int add(ProgramProto program) throws IOException {
        if (program == null || !program.hasBytecode() || !program.bytecode().hasRemaining()) return 0;
        Key key = new Key(String.valueOf(program.format()), program.bytecode().asReadOnlyBuffer());
        Integer found = ids.get(key);
        if (found != null) return found;
        if (ids.size() >= 65_536 || key.bytes.remaining() > (1 << 20)) throw new IOException("Molang program limit");
        nodes = 1; // synthetic root block, also counted by the reader
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            var portable = EncodedProgramMapper.decode(program, PortableProgramCodecs.v1()).program();
            block(out, portable.roots(), 0);
        } catch (UnsupportedOperationException | com.elfmcys.ysm.internal.expression.semaweave.program.ProgramStructuralException ignored) {
            ids.put(key, 0);
            return 0;
        }
        remainingNodes -= nodes;
        remaining -= bytes.size();
        if (remaining < 0 || remainingNodes < 0) throw new IOException("Molang table limit");
        entries.add(bytes.toByteArray());
        int id = entries.size();
        ids.put(key, id);
        return id;
    }

    void write(DataOutputStream out) throws IOException {
        out.writeInt(entries.size());
        for (byte[] entry : entries) {
            out.writeInt(entry.length);
            out.write(entry);
        }
    }

    private void block(DataOutputStream out, List<ProgramNode> values, int depth) throws IOException {
        if (values.size() > 4096) throw new UnsupportedOperationException();
        out.writeUTF("BLOCK");
        out.writeShort(values.size());
        for (var child : values) lower(out, child, depth + 1);
    }

    private static String symbol(ProgramNode.Symbol ref) {
        String name = ref.ref().name();
        return switch (ref.ref().domain()) {
            case EXTERNAL -> name.replace(':', '.');
            case INSTANCE -> MolangNames.isReservedRoamingSlot(name)
                    ? "r." + MolangNames.roamingMember(name) : "v." + name;
            case LOCAL -> name.equals("_this") ? "this" : "t." + name;
            case USER_FUNCTION -> "fn." + name;
        };
    }

    private static void name(DataOutputStream out, String name) throws IOException {
        if (name.length() > 1024) throw new UnsupportedOperationException();
        out.writeUTF(name);
    }

    private void lower(DataOutputStream out, ProgramNode node, int depth) throws IOException {
        if (depth > 80 || ++nodes > 32768 || out.size() > (2 << 20))
            throw new UnsupportedOperationException();
        int d = depth + 1;
        switch (node) {
            case ProgramNode.F32 x -> { out.writeUTF("NUM"); out.writeFloat(x.value()); }
            case ProgramNode.Bool x -> { out.writeUTF("NUM"); out.writeFloat(x.value() ? 1 : 0); }
            case ProgramNode.StringLiteral x -> { out.writeUTF("STR"); name(out, x.value()); }
            case ProgramNode.Unset x -> out.writeUTF("UNSET");
            case ProgramNode.Block x -> block(out, x.children(), depth);
            case ProgramNode.Unary x -> {
                out.writeUTF(x.operator().name());
                lower(out, x.operand(), d);
            }
            case ProgramNode.Binary x -> {
                out.writeUTF(x.operator().name());
                lower(out, x.left(), d);
                lower(out, x.right(), d);
            }
            case ProgramNode.Conditional x -> {
                out.writeUTF("IF");
                lower(out, x.condition(), d);
                lower(out, x.ifTrue(), d);
                lower(out, x.ifFalse(), d);
            }
            case ProgramNode.Coalesce x -> {
                out.writeUTF("DEFAULT");
                lower(out, x.left(), d);
                lower(out, x.right(), d);
            }
            case ProgramNode.Symbol x -> {
                boolean call = x.accessForm() == ProgramNode.AccessForm.INVOKE;
                out.writeUTF(call ? "CALL" : "READ");
                name(out, symbol(x));
                if (call) {
                    if (x.arguments().size() > 64) throw new UnsupportedOperationException();
                    out.writeShort(x.arguments().size());
                    for (var arg : x.arguments()) lower(out, arg, d);
                }
            }
            case ProgramNode.Member x -> {
                out.writeUTF("MEMBER");
                name(out, x.member());
                lower(out, x.target(), d);
            }
            case ProgramNode.Index x -> {
                out.writeUTF("INDEX");
                lower(out, x.target(), d);
                lower(out, x.index(), d);
            }
            case ProgramNode.Assignment x -> {
                out.writeUTF("SET");
                lower(out, x.target(), d);
                lower(out, x.value(), d);
            }
            case ProgramNode.Control x -> {
                out.writeUTF(x.operator().name());
                if (x.operator() == ProgramNode.ControlOperator.RETURN)
                    lower(out, x.value().orElseGet(ProgramNode.Unset::new), d);
            }
            case ProgramNode.Loop x -> {
                out.writeUTF("LOOP");
                lower(out, x.count(), d);
                lower(out, x.body(), d);
            }
            // Context switching and collection traversal require host object access.
            default -> throw new UnsupportedOperationException();
        }
    }
}
