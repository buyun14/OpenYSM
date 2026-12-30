package rip.ysm.sync26;

import java.util.*;

/** Numeric indexes refer to the recipient's own model. Never interpret a peer's data as a path or program. */
public record ModelState(String model, int texture, int revision, int sequence, int action, int age,
                         Map<Integer, Float> options, Map<Integer, Float> variables) {
    public static final int MAX_FIELDS = 64;
    public static final int MAX_INDEX = 4096;
    public static final int MAX_AGE = 20 * 60 * 60 * 24;
    public static final ModelState VANILLA = new ModelState("", 0, 0, 0, 0, 0, Map.of(), Map.of());

    public ModelState {
        if (!model.isEmpty() && !model.equals("default") && !isDigest(model))
            throw new IllegalArgumentException("Invalid model ID");
        if (texture < (model.isEmpty() ? 0 : 1) || texture > 1024
                || action < 0 || action > MAX_INDEX || age < 0 || age > MAX_AGE
                || action == 0 && age != 0
                || model.isEmpty() && (texture != 0 || action != 0 || !options.isEmpty() || !variables.isEmpty()))
            throw new IllegalArgumentException("Invalid model state");
        options = checked(options);
        variables = checked(variables);
    }

    private static boolean isDigest(String value) {
        if (value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f')) return false;
        }
        return true;
    }

    private static Map<Integer, Float> checked(Map<Integer, Float> fields) {
        if (fields.size() > MAX_FIELDS) throw new IllegalArgumentException("Too many model fields");
        for (var entry : fields.entrySet()) {
            if (entry.getKey() < 1 || entry.getKey() > MAX_INDEX || !Float.isFinite(entry.getValue())
                    || Math.abs(entry.getValue()) > 10000)
                throw new IllegalArgumentException("Invalid model field");
        }
        // Keep the order of menu changes when rebuilding interdependent switches for a late viewer.
        return Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    /** Time advances without generating packets. A later tracker receives the adjusted playhead. */
    public ModelState advanced(int ticks) {
        if (action == 0 || ticks <= 0) return this;
        return new ModelState(model, texture, revision, sequence, action,
                age + Math.min(ticks, MAX_AGE - age), options, variables);
    }

    public boolean sameControls(ModelState state) {
        return state != null && model.equals(state.model) && texture == state.texture && revision == state.revision
                && sequence == state.sequence && action == state.action && options.equals(state.options)
                && variables.equals(state.variables);
    }
}
