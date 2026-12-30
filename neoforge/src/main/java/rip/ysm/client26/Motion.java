package rip.ysm.client26;

import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel.*;
import java.util.List;
import org.joml.Matrix4f;

final class Motion {
    static final float RAD = (float) (Math.PI / 180);

    // Optional approximation for models whose sneak clips need an unavailable controller.
    // Counter-rotate the head and feet so they stay level.
    static float crouchPitch(String role) {
        return RAD * switch (role) {
            case "upbody" -> -24;
            case "head" -> 24;
            case "leftarm", "rightarm" -> 16;
            case "leftleg", "rightleg" -> 29;
            case "leftlowerleg", "rightlowerleg" -> -54;
            case "leftfoot", "rightfoot" -> 25;
            default -> 0;
        };
    }

    static boolean drawable(Matrix4f transform) {
        // PoseStack computes an inverse-transpose for normals, so reject singular matrices too.
        float determinant = transform.determinant3x3();
        return Float.isFinite(determinant) && Math.abs(determinant) >= 1e-9f && transform.isFinite();
    }

    private static int upperBound(List<RawKeyframe> keys, float time) {
        int low = 0, high = keys.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (keys.get(mid).timestamp <= time) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    static float sample(List<RawKeyframe> keys, float time, int axis, float fallback) {
        return sample(keys, upperBound(keys, time), time, axis, fallback);
    }

    private static float sample(List<RawKeyframe> keys, int low, float time, int axis, float fallback) {
        if (keys.isEmpty()) return fallback;
        RawKeyframe from = keys.get(Math.max(0, low - 1));
        float a = value(from.postData, axis, fallback);
        if (low == 0 || low == keys.size() || from.interpolationMode == 1) return a;
        RawKeyframe to = keys.get(low);
        float b = value(to.hasPreData ? to.preData : to.postData, axis, fallback);
        float t = (time - from.timestamp) / (to.timestamp - from.timestamp);
        if (from.interpolationMode != 2) return a + (b - a) * t;
        float prev = value(keys.get(Math.max(0, low - 2)).postData, axis, a);
        float next = value(keys.get(Math.min(keys.size() - 1, low + 1)).postData, axis, b);
        return a + .5f * t * (b - prev + t * (2 * prev - 5 * a + 4 * b - next + t * (3 * (a - b) + next - prev)));
    }

    private static float value(Object[] values, int axis, float fallback) {
        Object value = values[axis];
        if (value instanceof Number n) {
            float number = n.floatValue();
            return Float.isFinite(number) ? number : fallback;
        }
        // Some exporters quote constants. Cache those as numbers and leave actual Molang intact.
        if (value instanceof String raw) {
            String literal = raw.trim();
            if (literal.isEmpty()) return fallback;
            for (int i = 0; i < literal.length(); i++) {
                char ch = literal.charAt(i);
                if ((ch < '0' || ch > '9') && ch != '.' && ch != '-' && ch != '+' && ch != 'e' && ch != 'E')
                    return fallback;
            }
            try {
                float number = Float.parseFloat(literal);
                if (Float.isFinite(number)) {
                    if (values.getClass() == Object[].class) values[axis] = number;
                    return number;
                }
            } catch (NumberFormatException ignored) {
                // Non-literal channels, e.g. "1-2", require Molang evaluation.
            }
        }
        return fallback;
    }

    static void pose(Matrix4f transform, RawBone bone, RawBoneAnimation track, float seconds,
                     float pitch, float yaw, float roll) {
        pose(transform, bone, track, seconds, pitch, yaw, roll, false);
    }

    static void pose(Matrix4f transform, RawBone bone, RawBoneAnimation track, float seconds,
                     float pitch, float yaw, float roll, boolean overrideRotation) {
        float sx = 1, sy = 1, sz = 1;
        if (track != null) {
            // Each vector channel shares timestamps across X, Y and Z.
            if (!track.position.isEmpty()) {
                int i = upperBound(track.position, seconds);
                transform.translate(-sample(track.position, i, seconds, 0, 0) / 16,
                        sample(track.position, i, seconds, 1, 0) / 16, sample(track.position, i, seconds, 2, 0) / 16);
            }
            if (!overrideRotation && !track.rotation.isEmpty()) {
                int i = upperBound(track.rotation, seconds);
                pitch -= RAD * sample(track.rotation, i, seconds, 0, 0);
                yaw -= RAD * sample(track.rotation, i, seconds, 1, 0);
                roll += RAD * sample(track.rotation, i, seconds, 2, 0);
            }
            if (!track.scale.isEmpty()) {
                int i = upperBound(track.scale, seconds);
                sx = sample(track.scale, i, seconds, 0, 1);
                sy = sample(track.scale, i, seconds, 1, 1);
                sz = sample(track.scale, i, seconds, 2, 1);
            }
        }
        apply(transform, bone, pitch, yaw, roll, sx, sy, sz);
    }

    static void pose(Matrix4f transform, RawBone bone, float[] frame, float pitch, float yaw, float roll) {
        transform.translate(-frame[3] / 16, frame[4] / 16, frame[5] / 16);
        apply(transform, bone, pitch - RAD * frame[0], yaw - RAD * frame[1], roll + RAD * frame[2],
                frame[6], frame[7], frame[8]);
    }

    private static void apply(Matrix4f transform, RawBone bone, float pitch, float yaw, float roll,
                              float sx, float sy, float sz) {
        pitch += bone.rotation[0];
        yaw += bone.rotation[1];
        roll += bone.rotation[2];
        boolean rotate = pitch != 0 || yaw != 0 || roll != 0;
        boolean scale = sx != 1 || sy != 1 || sz != 1;
        if (!rotate && !scale) return;
        float x = bone.pivot[0] / 16, y = bone.pivot[1] / 16, z = bone.pivot[2] / 16;
        transform.translate(x, y, z);
        if (rotate) transform.rotateZYX(roll, yaw, pitch);
        if (scale) transform.scale(sx, sy, sz);
        transform.translate(-x, -y, -z);
    }
}
