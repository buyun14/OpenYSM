import com.elfmcys.ysm.format.schema.file.FileChunkDataSource;
import com.elfmcys.ysm.format.schema.model.ModelFileView;
import com.elfmcys.ysm.format.schema.model.views.ModelInfoView;
import com.elfmcys.ysm.proto.mixel.asset.model.ModelDataProto;
import com.elfmcys.ysm.proto.mixel.asset.model.data.*;
import com.elfmcys.ysm.proto.mixel.common.ProgramProto;
import com.elfmcys.ysm.proto.mixel.common.StringPairProto;

import java.io.DataOutputStream;
import java.io.IOException;
import java.util.*;

/** OYA v1/v2. Keep the OYC geometry cache usable by older clients. */
final class AnimWriter {
    static final int MAGIC = 0x4f594101;
    static final int MAGIC_V2 = 0x4f594102;
    private final DataOutputStream out;
    private final ProgramWriter programs = new ProgramWriter();
    private int tracks, keys, events, states, lastProgram;
    // Match the aggregate limits in the client-side AnimationSet reader.
    private int remaining = 1_500_000, nameBudget = 8 << 20;

    AnimWriter(DataOutputStream out) { this.out = out; }

    void write(ModelFileView model, FileChunkDataSource chunks, ModelDataProto data, String key,
               List<String> textures) throws IOException {
        var files = data.animationFiles();
        int main = files.containsKey("main") ? files.get("main").animations().size() : 0;
        int extra = files.containsKey("extra") ? files.get("extra").animations().size() : 0;
        int arm = files.containsKey("arm") ? files.get("arm").animations().size() : 0;
        var fpFile = files.containsKey("fp_arm") ? files.get("fp_arm") : files.get("fp.arm");
        int fpArm = fpFile == null ? 0 : fpFile.animations().size();
        out.writeInt(fpArm > 0 ? MAGIC_V2 : MAGIC);
        out.writeUTF(key);

        count(main + extra + arm + fpArm, 4096, "clips");
        Set<String> actions = new HashSet<>();
        for (String file : List.of("main", "arm", "extra")) {
            if (!files.containsKey(file)) continue;
            for (var animation : files.get(file).animations()) {
                if (file.equals("extra")) actions.add(animation.name());
                clip(file, animation);
            }
        }
        if (fpFile != null) {
            for (var animation : fpFile.animations()) clip("fp_arm", animation);
        }

        var controllers = data.animationControllers();
        var paths = new ArrayList<>(controllers.keySet());
        Collections.sort(paths);
        int controllerCount = 0;
        for (var path : paths) controllerCount = Math.addExact(controllerCount, controllers.get(path).controllers().size());
        count(controllerCount, 1024, "controllers");
        for (var path : paths) {
            for (var controller : controllers.get(path).controllers()) {
                text(path);
                text(controller.name());
                text(controller.defaultState().orElse(""));
                states += count(controller.states().size(), 32768 - states, "states");
                for (var state : controller.states()) state(state);
            }
        }

        var menu = menu(model.getMetadata(), actions);
        count(menu.size(), 4096, "menu entries");
        for (var button : menu.entrySet()) {
            text(button.getKey());
            text(button.getValue());
        }

        var strings = model.getCommon().readStringData(() -> false, chunks);
        int functions = strings == null ? 0 : strings.userFunctions().size();
        count(functions, 65536, "functions");
        if (strings != null) {
            for (var function : strings.userFunctions()) {
                text(function.name());
                program(function.body());
            }
        }
        int forms = forms(model.getMetadata());
        out.writeInt(0); // No standalone initialization programs in this MXC schema.
        count(textures.size(), 64, "texture names");
        for (var texture : textures) text(texture);
        programs.write(out);
        System.out.printf("  arm=%d fp_arm=%d%n", arm, fpArm);
        System.out.printf("  OYA main=%d extra=%d tracks=%d keys=%d events=%d controllers=%d states=%d"
                        + " menu=%d functions=%d forms=%d programs=%d%n",
                main, extra, tracks, keys, events, controllerCount, states, menu.size(), functions, forms, lastProgram);
    }

    private int forms(ModelInfoView info) throws IOException {
        var buttons = info.getSettings().extraAnimationButtons();
        count(buttons.size(), 4096, "configuration groups");
        int forms = 0, labels = 0;
        for (var button : buttons) {
            text(button.id());
            text(button.name());
            forms += count(button.configForms().size(), 4096 - forms, "forms");
            int index = 0;
            for (var form : button.configForms()) {
                String base = "properties.extra_animation_buttons." + button.id() + ".config_forms." + index++;
                text(form.type().toLowerCase(Locale.ROOT));
                text(info.translateWithEnglishFallback(base + ".title", "zh_cn", form.title()));
                text(info.translateWithEnglishFallback(base + ".description", "zh_cn", form.description()));
                program(form.readProgram());
                out.writeFloat(Float.isFinite(form.step()) ? form.step() : 0);
                out.writeFloat(Float.isFinite(form.min()) ? form.min() : 0);
                out.writeFloat(Float.isFinite(form.max()) ? form.max() : 0);
                labels += count(form.labels().size(), 65536 - labels, "labels");
                int labelIndex = 0;
                for (var label : form.labels()) {
                    text(info.translateWithEnglishFallback(base + ".labels." + labelIndex++, "zh_cn", label.name()));
                    program(label.actionProgram());
                }
                program(form.writeProgram());
            }
        }
        return forms;
    }

    private int count(int n, int limit, String what) throws IOException {
        if (n < 0 || n > limit || (remaining -= n) < 0)
            throw new IOException("Too many animation " + what + ": " + n);
        out.writeInt(n);
        return n;
    }

    private void text(String value) throws IOException {
        if ((nameBudget -= value.length()) < 0) throw new IOException("Animation string limit");
        out.writeUTF(value);
    }

    private void program(ProgramProto value) throws IOException {
        int id = value == null ? 0 : programs.add(value);
        lastProgram = Math.max(lastProgram, id);
        out.writeInt(id);
    }

    private void instructions(List<ProgramProto> values) throws IOException {
        count(values.size(), 65536, "instructions");
        for (var value : values) program(value);
    }

    private void scalar(ExpressionValueProto value, float fallback) throws IOException {
        float number = value != null && value.hasNum() ? value.num() : fallback;
        out.writeFloat(Float.isFinite(number) ? number : fallback);
        program(value != null && value.hasProgram() ? value.program() : null);
    }

    private void vector(List<ExpressionValueProto> values, float fallback) throws IOException {
        for (int axis = 0; axis < 3; axis++)
            scalar(values.isEmpty() ? null : values.get(values.size() < 3 ? 0 : axis), fallback);
    }

    private void clip(String file, AnimationProto clip) throws IOException {
        text(file);
        text(clip.name());
        out.writeFloat(Float.isFinite(clip.length()) ? clip.length() / 20f : 0f);
        int loop = clip.loopValue().orElse(2);
        out.writeInt(loop == 1 || loop == 3 ? loop : 2);
        scalar(clip.hasBlendWeight() ? clip.blendWeightUnsafe() : null, 1);
        tracks += count(clip.boneAnimations().size(), 100_000 - tracks, "tracks");
        for (var bone : clip.boneAnimations()) {
            text(bone.boneName());
            channel(bone.rotation(), 0);
            channel(bone.position(), 0);
            channel(bone.scale(), 1);
        }
        events += count(clip.instructionKeyframes().size(), 100_000 - events, "events");
        var timeline = new ArrayList<>(clip.instructionKeyframes());
        timeline.sort(Comparator.comparingDouble(InstructionKeyFrameProto::startTick));
        for (var event : timeline) {
            seconds(event.startTick());
            instructions(event.programs());
        }
    }

    private void seconds(float ticks) throws IOException {
        if (!Float.isFinite(ticks)) throw new IOException("Non-finite animation time");
        out.writeFloat(ticks / 20f);
    }

    private void channel(List<BoneKeyFrameProto> frames, float fallback) throws IOException {
        keys += count(frames.size(), 1_000_000 - keys, "keys");
        if (frames.isEmpty()) return;
        var ordered = new ArrayList<>(frames);
        ordered.sort(Comparator.comparingDouble(BoneKeyFrameProto::startTick));
        for (var frame : ordered) {
            seconds(frame.startTick());
            out.writeInt(frame.easingTypeValue());
            out.writeBoolean(!frame.post().isEmpty());
            vector(frame.pre(), fallback);
            if (!frame.post().isEmpty()) vector(frame.post(), fallback);
        }
    }

    private void state(StateProto state) throws IOException {
        text(state.name());
        // Unlike keyframe times, controller blend lengths are already in seconds.
        // A segmented blend is approximated by a linear ramp of the same duration.
        float duration = 0;
        if (state.hasBlendTransition()) {
            var blend = state.blendTransition().orElseThrow();
            if (blend.hasLinearLength()) duration = blend.linearLengthUnsafe();
            else if (blend.points().size() >= 2)
                for (var point : blend.points()) duration = Math.max(duration, point.key());
        }
        out.writeFloat(Float.isFinite(duration) ? Math.max(0, duration) : 0);
        count(state.animations().size(), 65536, "state clips");
        for (var ref : state.animations()) {
            text(ref.name());
            program(ref.condition());
        }
        count(state.transitions().size(), 65536, "transitions");
        for (var transition : state.transitions()) {
            text(transition.dst());
            program(transition.condition());
        }
        instructions(state.onEntry());
        instructions(state.onExit());
    }

    // Flatten reachable pages. Return buttons and configuration-only controls
    // do not correspond to playable extra clips.
    private static Map<String, String> menu(ModelInfoView info, Set<String> actions) {
        Map<String, String> titles = new LinkedHashMap<>();
        var pages = new ArrayDeque<List<StringPairProto>>();
        var seen = new HashSet<String>();
        pages.add(info.getExtraAnimations());
        while (!pages.isEmpty()) {
            for (var button : pages.remove()) {
                String id = button.key();
                if (id.startsWith("#")) {
                    var page = info.getExtraAnimationClassifications().get(id.substring(1));
                    if (!id.equals("#return") && page != null && seen.add(id)) pages.add(page.extraAnimation());
                    continue;
                }
                if (!actions.contains(id)) continue;
                String title = button.value_();
                if (title.startsWith("#")) {
                    var config = info.getExtraAnimationButtons().get(title.substring(1));
                    title = config == null ? "" : config.name();
                }
                title = info.translateWithEnglishFallback("properties.extra_animation." + id, "zh_cn", title);
                titles.putIfAbsent(id, title.isBlank() ? id : title);
            }
        }
        return titles;
    }
}
