package rip.ysm.client26;

import com.google.gson.Gson;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.CalculateDetachedCameraDistanceEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderArmEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

@Mod(value = "yes_steve_model", dist = Dist.CLIENT)
public final class OpenYsm {
    private static final Logger LOG = LogUtils.getLogger();
    private static final Path ROOT = FMLPaths.CONFIGDIR.get().resolve("yes_steve_model");
    private static final Path MODELS = ROOT.resolve("custom");
    private static final Path CONFIG = ROOT.resolve("openysm-26.json");
    private static final Gson JSON = new Gson();
    private static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("yes_steve_model", "local/avatar");
    private final ClientSync sync;
    private int revision;
    private record Choice(String model, int texture, Boolean firstPersonArm) {
        Choice(String model, int texture) { this(model, texture, null); }
        boolean showFirstPersonArm() { return firstPersonArm == null || firstPersonArm; }
    }
    private Choice selection = new Choice("default", 0);
    private Avatar avatar;
    private boolean backgroundRendered;
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("OpenYSM-model-loader").factory());
    private volatile long generation;

    private int textureCount;
    private int textureSlot;
    private final KeyMapping menu = new KeyMapping("key.yes_steve_model.player_model.desc",
            KeyConflictContext.IN_GAME, KeyModifier.ALT, InputConstants.Type.KEYBOARD, InputConstants.KEY_Y,
            KeyMapping.Category.MISC);

    public OpenYsm(IEventBus modBus) {
        sync = new ClientSync(modBus, MODELS, ROOT.resolve("openysm-sync-26.json"));
        modBus.addListener((RegisterKeyMappingsEvent e) -> e.register(menu));
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::commands);
        bus.addListener(this::tick);
        bus.addListener(this::login);
        bus.addListener(this::logout);
        bus.addListener(this::render);
        bus.addListener(this::renderArm);
        bus.addListener(this::renderHand);
        bus.addListener((RenderFrameEvent.Pre e) -> backgroundRendered = false);
        bus.addListener((CalculateDetachedCameraDistanceEvent e) -> {
            var player = Minecraft.getInstance().player;
            if (avatar != null && player != null && e.isCameraFlipped() && e.getCamera().entity() == player)
                e.setDistance(avatar.cameraDistance(e.getDistance()));
        });
        LOG.info("OpenYSM 26.3 client ready");
    }

    private void render(RenderPlayerEvent.Pre<?> event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        int id = event.getRenderState().id;
        if (mc.player.getId() == id) {
            if (avatar != null) avatar.submit(event, mc.player);
        } else if (sync.enabled() && mc.level.getEntity(id) instanceof AbstractClientPlayer player) {
            Avatar other = sync.avatar(player.getUUID());
            if (other != null) other.submit(event, player);
        }
    }

    private void renderArm(RenderArmEvent event) {
        var mc = Minecraft.getInstance();
        if (selection.showFirstPersonArm() && avatar != null && mc.player != null)
            avatar.submitArm(event, mc.player);
    }

    private void renderHand(RenderHandEvent event) {
        var mc = Minecraft.getInstance();
        if (!backgroundRendered && selection.showFirstPersonArm() && avatar != null && mc.player != null
                && avatar.hasFirstPersonBackground()) {
            backgroundRendered = true;
            avatar.submitFirstPersonBackground(event, mc.player);
        }
    }

    private void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        ++generation;
        sync.logout();
        if (avatar != null) {
            avatar = null;
            Minecraft.getInstance().getTextureManager().release(TEXTURE);
        }
    }

    private void login(ClientPlayerNetworkEvent.LoggingIn event) {
        sync.login();
        selection = new Choice("default", 0);
        try {
            Files.createDirectories(MODELS);
            if (Files.isRegularFile(CONFIG)) {
                var saved = JSON.fromJson(Files.readString(CONFIG), Choice.class);
                if (saved != null && saved.model != null) selection = saved;
            }
        } catch (Exception e) {
            LOG.warn("OpenYSM could not read local selection", e);
        }
        select(selection, false);
    }

    private int message(String text) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.sendSystemMessage(Component.literal("[OpenYSM] " + text));
        return 1;
    }

    private int select(Choice next, boolean save) {
        var mc = Minecraft.getInstance();
        long ticket = ++generation;
        if (next.model.isEmpty()) {
            if (avatar != null) mc.getTextureManager().release(TEXTURE);
            avatar = null;
            revision++;
            remember(next, save);
            return save ? message("已恢复原版模型") : 1;
        }
        // Decoding large models must not stall the game loop. Only the most recent selection
        // may upload its texture. The previous model stays visible until that upload succeeds.
        LOADER.execute(() -> {
            if (generation != ticket) return;
            try {
                ModelPack pack = ModelPack.load(MODELS, next.model, next.texture);
                if (generation != ticket) return;
                NativeImage png = decode(pack);
                try {
                    boolean translucent = hasPartialAlpha(png);
                    mc.execute(() -> install(ticket, next, save, pack, png, translucent));
                } catch (Exception e) {
                    png.close();
                    throw e;
                }
            } catch (Exception e) {
                mc.execute(() -> failed(ticket, next, e));
            }
        });
        return 1;
    }

    static NativeImage decode(ModelPack pack) throws IOException {
        NativeImage png = NativeImage.read(pack.basePng() == null ? pack.png() : pack.basePng());
        try {
            if (pack.basePng() != null) applyPatch(png, pack.png());
            return png;
        } catch (IOException | RuntimeException e) {
            png.close();
            throw e;
        }
    }

    // Some alternate textures only replace a subset of the original atlas at native pixel coordinates.
    private static void applyPatch(NativeImage base, byte[] data) throws IOException {
        try (var patch = NativeImage.read(data)) {
            if (patch.getWidth() > base.getWidth() || patch.getHeight() > base.getHeight())
                throw new IOException("差分贴图超过主贴图尺寸");
            for (int y = 0; y < patch.getHeight(); y++)
                for (int x = 0; x < patch.getWidth(); x++) {
                    int color = patch.getPixel(x, y);
                    if ((color >>> 24) != 0) base.setPixel(x, y, color);
                }
        }
    }

    static boolean hasPartialAlpha(NativeImage png) {
        var pixels = png.getPixelBytes();
        for (int i = 3; i < pixels.limit(); i += 4) {
            int a = pixels.get(i) & 255;
            if (a != 0 && a != 255) return true;
        }
        return false;
    }

    private void install(long ticket, Choice next, boolean save, ModelPack pack, NativeImage png, boolean translucent) {
        if (generation != ticket) {
            png.close();
            return;
        }
        try {
            var ready = new Avatar(pack, TEXTURE, translucent);
            if (avatar != null && next.model.equals(selection.model) && next.texture != selection.texture)
                ready.copySettings(avatar);
            var texture = new DynamicTexture(() -> "OpenYSM avatar", png);
            Minecraft.getInstance().getTextureManager().register(TEXTURE, texture);
            avatar = ready;
            textureCount = pack.textureCount();
            textureSlot = pack.textureSlot();
        } catch (RuntimeException e) {
            png.close();
            failed(ticket, next, e);
            return;
        }
        revision++;
        sync.selected(next.model, next.equals(selection));
        remember(next, save);
        String name = avatar.textureName(textureSlot);
        LOG.info("OpenYSM loaded {} ({} bones) texture={}/{} translucent={}{}", next.model,
                pack.joints().size(), textureSlot, textureCount, translucent, name.isEmpty() ? "" : " textureName=" + name);
        if (save) message("已加载 " + next.model + "，贴图 " + textureLabel(textureSlot));
    }

    private void failed(long ticket, Choice next, Exception e) {
        if (ticket != generation) return;
        LOG.warn("Cannot load OpenYSM model {}", next.model, e);
        message("加载失败，保留当前显示。" + (e instanceof java.io.FileNotFoundException
                ? e.getMessage() : "请检查模型文件或查看日志。"));
    }

    private void remember(Choice next, boolean save) {
        selection = next;
        if (!save) return;
        try {
            Files.writeString(CONFIG, JSON.toJson(next));
        } catch (IOException e) {
            LOG.warn("OpenYSM could not save local selection", e);
            message("无法保存选择，重启后将丢失。");
        }
    }

    private List<String> models() {
        try {
            return ModelPack.list(MODELS);
        } catch (IOException e) {
            LOG.warn("Cannot list OpenYSM models", e);
            return List.of("default");
        }
    }

    private String textureLabel(int slot) {
        String name = avatar.textureName(slot);
        return slot + "/" + textureCount + (name.isEmpty() ? "" : "  " + name);
    }

    private Stream<String> textureSuggestions() {
        Avatar current = avatar;
        if (current == null) return Stream.empty();
        return IntStream.rangeClosed(1, textureCount).boxed()
                .flatMap(slot -> Stream.of(slot.toString(), current.textureName(slot)))
                .filter(s -> !s.isEmpty()).distinct();
    }

    private int selectTexture(String input) {
        if (avatar == null) return message("请先选择模型");
        String requested = input.strip();
        int slot = 0;
        // Preserve the original one-based command when a name is itself a number.
        if (requested.matches("[0-9]+")) {
            try {
                slot = Integer.parseInt(requested);
            } catch (NumberFormatException ignored) {
                // An overflowing number is also outside the available slot range.
            }
            if (slot < 1 || slot > textureCount) return message("贴图序号范围 1–" + textureCount);
        } else {
            for (int i = 1; i <= textureCount; i++) {
                if (requested.isEmpty() || !requested.equals(avatar.textureName(i))) continue;
                if (slot != 0) return message("多个贴图同名，请输入贴图序号");
                slot = i;
            }
            if (slot == 0) return message("找不到该贴图，请按 Tab 查看候选项，或输入 1–" + textureCount + " 的序号");
        }
        return select(new Choice(selection.model, slot, selection.firstPersonArm), true);
    }

    private Map<String, String> actions() {
        return avatar == null ? Map.of() : avatar.actions();
    }

    private static String title(String text) {
        return text == null ? "" : ChatFormatting.stripFormatting(text).strip();
    }

    private static String actionLabel(String id, String text) {
        String label = title(text);
        return label.isEmpty() || label.equals(id) ? id : label + "  (" + id + ")";
    }

    private Stream<String> actionSuggestions() {
        var available = actions();
        return Stream.concat(available.keySet().stream(), available.values().stream().map(OpenYsm::title))
                .filter(s -> !s.isBlank()).distinct();
    }

    private int listActions() {
        var available = actions();
        if (available.isEmpty()) return message(avatar == null ? "请先选择模型" : "当前模型没有可选动作");
        var labels = available.entrySet().stream()
                .map(e -> actionLabel(e.getKey(), e.getValue())).toList();
        for (int i = 0; i < labels.size(); i += 6)
            message(String.join("、", labels.subList(i, Math.min(i + 6, labels.size()))));
        return 1;
    }

    private int play(String input) {
        if (avatar == null) return message("请先选择模型");
        var available = actions();
        String requested = input.strip();
        String id = requested;
        // Keep exact IDs authoritative. A translated title can refer to more than one action.
        if (!available.containsKey(id) && !id.isEmpty()) {
            var matches = available.entrySet().stream().filter(e -> title(e.getValue()).equals(requested))
                    .map(Map.Entry::getKey).limit(2).toList();
            if (matches.size() > 1) return message("多个动作同名，请用 /openysm actions 查看并输入动作 ID");
            if (!matches.isEmpty()) id = matches.getFirst();
        }
        if (id.isEmpty() || !avatar.play(id)) return message("无法播放该动作，请用 /openysm actions 查看可用动作");
        LOG.info("OpenYSM play {}", id);
        return message("播放 " + actionLabel(id, available.get(id)));
    }

    private int stop() {
        if (avatar == null) return message("请先选择模型");
        avatar.stop();
        return message("已停止动作，保留当前形态与设置");
    }

    private int reset() {
        if (avatar == null) return message("请先选择模型");
        avatar.reset();
        revision++;
        return message("已停止动作并重置当前模型变量");
    }

    private static String number(float value) {
        return new java.math.BigDecimal(Float.toString(value)).setScale(5, java.math.RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString();
    }

    private Stream<String> optionSuggestions() {
        Avatar current = avatar;
        if (current == null) return Stream.empty();
        return current.actions().keySet().stream().filter(id -> current.form(id) != null);
    }

    private boolean configure(String id, float value) {
        if (avatar == null) {
            message("请先选择模型");
            return false;
        }
        var form = avatar.form(id);
        if (form == null) {
            message("未找到配置项，请用 /openysm actions 查看 cfg 编号");
            return false;
        }
        boolean valid = Float.isFinite(value) && switch (form.type()) {
            case "radio" -> value >= 0 && value < form.choices().length && value == (int)value;
            case "checkbox" -> value == 0 || value == 1;
            case "range" -> value >= form.min() && value <= form.max();
            default -> false;
        };
        if (!valid || !avatar.configure(id, value)) {
            message(id + " 可用值" + switch (form.type()) {
                case "radio" -> "为从 0 到 " + (form.choices().length - 1) + " 的整数";
                case "checkbox" -> "为 0 或 1";
                case "range" -> "为 " + number(form.min()) + " 至 " + number(form.max());
                default -> "请在动作菜单中查看";
            });
            return false;
        }
        LOG.info("OpenYSM option {} {}", id, value);
        return true;
    }

    private int option(String input, float value) {
        String id = input.matches("[0-9]+") ? "cfg" + input : input;
        if (!configure(id, value)) return 0;
        return message(actionLabel(id, actions().get(id)) + " = " + number(avatar.value(id)));
    }

    private int setVariable(String name, float value) {
        if (avatar == null) return message("请先选择模型");
        if (name.length() > 128 || name.equalsIgnoreCase("this")
                || !name.matches("(?i)(?:(?:v|variable|r|roaming)\\.(?:[\\p{L}\\p{N}_]+\\.)*)?[\\p{L}\\p{N}_]+")
                || !Float.isFinite(value) || Math.abs(value) > 10000)
            return message("请使用当前模型变量名和 -10000 至 10000 的数值，例如 /openysm var v.mode 1");
        avatar.variable(name, value);
        return message("当前模型 " + name + " = " + value);
    }

    private int setFirstPersonArm(boolean enabled) {
        remember(new Choice(selection.model, selection.texture, enabled), true);
        return message("第一人称手臂已" + (enabled ? "开启" : "关闭") + handDetail());
    }

    private String handDetail() {
        if (avatar == null) return "";
        return avatar.hasDedicatedArm() ? "（当前模型含专用手臂）" : "（当前模型将回退主模型手臂）";
    }

    private void tick(ClientTickEvent.Post e) {
        var mc = Minecraft.getInstance();
        if (avatar != null && mc.player != null) avatar.advanceUnseen(mc.player);
        sync.tick(avatar, selection.model, revision);
        while (menu.consumeClick()) {
            if (mc.player != null && mc.gui.screen() == null) mc.gui.setScreen(new Selector());
        }
    }

    private final class Selector extends Screen {
        private final List<String> choices = models();
        private int page, top, pages, modelPage, actionPage;
        private boolean showActions;
        private Avatar shown;
        private String optionId, heading, footer;

        Selector() { super(Component.literal("OpenYSM  ·  本地模型")); }

        private Button button(String text, int x, int y, int w, Runnable action) {
            String visible = font.plainSubstrByWidth(text, Math.max(0, w - 10));
            Button result = addRenderableWidget(Button.builder(Component.literal(visible), b -> action.run())
                    .bounds(x, y, w, 20).build());
            if (!text.equals(visible)) result.setTooltip(Tooltip.create(Component.literal(text)));
            return result;
        }

        private void choose(Choice choice) {
            onClose();
            select(choice, true);
        }

        private void toggleActions() {
            optionId = null;
            if (!showActions) modelPage = page;
            showActions = !showActions;
            page = showActions ? 0 : modelPage;
            rebuildWidgets();
        }

        private void openOption(String id) {
            optionId = id;
            actionPage = page;
            page = 0;
            var form = shown.form(id);
            if (form.type().equals("radio"))
                page = Math.max(0, Math.round(shown.value(id))) / rowLimit();
            rebuildWidgets();
        }

        private void backToActions() {
            optionId = null;
            page = actionPage;
            rebuildWidgets();
        }

        @Override public void onClose() {
            if (optionId != null) backToActions();
            else super.onClose();
        }

        private int rowLimit() {
            return Math.clamp((height - 116) / 22, 1, 7);
        }

        private void setOption(float value) {
            if (shown == avatar && configure(optionId, value)) rebuildWidgets();
        }

        private void initOption(AnimationSet.Form form) {
            float value = shown.value(optionId);
            boolean radio = form.type().equals("radio");
            int count = radio ? form.choices().length : 1;
            int rows = Math.clamp(count, 1, rowLimit());
            pages = Math.max(1, (count + rows - 1) / rows);
            page = Math.clamp(page, 0, pages - 1);
            int w = Math.min(232, width - 12);
            int x = (width - w) / 2;
            top = Math.max(0, (height - 102 - rows * 22) / 2);
            int y = top + 28;
            heading = optionId + "  " + OpenYsm.title(form.title());
            footer = "当前值 " + number(value);
            if (radio) {
                int selected = Math.round(value);
                for (int i = 0; i < rows && page * rows + i < count; i++) {
                    int index = page * rows + i;
                    String label = OpenYsm.title(form.choices()[index].name());
                    String mark = selected == index ? "✓  " : "";
                    button(mark + index + "  " + label, x, y + i * 22, w, () -> setOption(index));
                }
                if (count == 0) button("没有可选项", x, y, w, () -> {}).active = false;
                y += rows * 22 + 3;
                button("<", x, y, 30, () -> { page--; rebuildWidgets(); }).active = page > 0;
                button(">", x + w - 30, y, 30, () -> { page++; rebuildWidgets(); }).active = page + 1 < pages;
                if (selected >= 0 && selected < count)
                    footer += "  " + OpenYsm.title(form.choices()[selected].name());
            } else if (form.type().equals("checkbox")) {
                boolean enabled = value > 0;
                button(enabled ? "✓  已开启 · 点击关闭" : "已关闭 · 点击开启", x, y, w,
                        () -> setOption(enabled ? 0 : 1));
                y += 25;
            } else {
                float min = form.min(), max = form.max();
                float step = form.step() > 0 ? form.step() : 1;
                footer = "每步 " + number(step);
                button("−", x, y, 30, () -> setOption(Math.max(min, value - step))).active = value > min;
                button(number(value), x + 32, y, w - 64, () -> {}).active = false;
                button("+", x + w - 30, y, 30, () -> setOption(Math.min(max, value + step))).active = value < max;
                y += 25;
                button("最小 " + number(min), x, y, w / 2 - 1, () -> setOption(min)).active = value > min;
                button("最大 " + number(max), x + w / 2 + 1, y, w / 2 - 1, () -> setOption(max)).active = value < max;
            }
            button("返回动作", x, y + 23, w / 2 - 1, this::backToActions);
            button("完成", x + w / 2 + 1, y + 23, w / 2 - 1, super::onClose);
        }

        @Override public void tick() {
            // A background model selection can finish while the menu is open.
            if (shown != avatar) {
                if (showActions) toggleActions();
                else rebuildWidgets();
            }
        }

        @Override protected void init() {
            if (shown != avatar) optionId = null;
            shown = avatar;
            var available = actions();
            if (optionId != null) {
                var form = shown.form(optionId);
                if (form != null) {
                    initOption(form);
                    return;
                }
                optionId = null;
                page = actionPage;
            }
            if (showActions && available.isEmpty()) {
                showActions = false;
                page = modelPage;
            }
            var entries = showActions ? List.copyOf(available.keySet()) : choices;
            heading = showActions ? "OpenYSM  ·  动作" : getTitle().getString();
            footer = showActions ? selection.model : "config/yes_steve_model/custom";
            boolean offerSync = !showActions && sync.available() && height >= 150;
            boolean offerBottom = !showActions && height >= 150;
            int capacity = Math.max(1, rowLimit() - (offerBottom ? 1 : 0));
            int rows = Math.min(entries.size(), capacity);
            pages = (entries.size() + rows - 1) / rows;
            page = Math.min(page, pages - 1);
            int w = Math.min(232, width - 12);
            int x = (width - w) / 2;
            top = Math.max(0, (height - 102 - rows * 22 - (offerBottom ? 23 : 0)) / 2);
            int y = top + 28;
            for (int i = 0; i < rows && page * rows + i < entries.size(); i++) {
                String id = entries.get(page * rows + i);
                String text = showActions ? actionLabel(id, available.get(id)) : id;
                boolean option = showActions && shown.form(id) != null;
                boolean current = shown != null && id.equals(showActions ? shown.playing() : selection.model);
                String label = (option ? "设置  " : current ? "✓  " : "") + text;
                button(label, x, y + i * 22, w, () -> {
                    if (!showActions) choose(new Choice(id, 0, selection.firstPersonArm));
                    else if (shown == avatar && option) openOption(id);
                    else if (shown == avatar) {
                        onClose();
                        play(id);
                    }
                });
            }
            y += rows * 22 + 3;
            int third = (w - 4) / 3;
            button("<", x, y, 30, () -> { page--; rebuildWidgets(); }).active = page > 0;
            button(">", x + w - 30, y, 30, () -> { page++; rebuildWidgets(); }).active = page + 1 < pages;
            if (showActions) {
                int half = (w - 66) / 2;
                button("停止动作", x + 32, y, half, () -> {
                    if (shown == avatar) {
                        onClose();
                        stop();
                    }
                }).setTooltip(Tooltip.create(Component.literal("结束额外动作，保留模型变量和已选设置")));
                button("重置模型", x + 34 + half, y, w - 66 - half, () -> {
                    if (shown == avatar) {
                        onClose();
                        reset();
                    }
                }).setTooltip(Tooltip.create(Component.literal("结束动作，恢复初始形态和设置，保留贴图")));
                button("返回模型", x, y + 23, w - third - 2, this::toggleActions);
            } else {
                int actionsWidth = (w - 64) * 2 / 5;
                var cycle = button((w < 215 ? "贴图 " : "下一张贴图 ") + (shown == null ? "–" : textureSlot + "/" + textureCount),
                        x + 32, y, w - 66 - actionsWidth,
                        () -> choose(new Choice(selection.model, textureSlot % textureCount + 1, selection.firstPersonArm)));
                cycle.active = shown != null && textureCount > 1;
                if (shown != null && !shown.textureName(textureSlot).isEmpty()) {
                    String next = cycle.active ? "\n下一张 " + textureLabel(textureSlot % textureCount + 1) : "";
                    cycle.setTooltip(Tooltip.create(Component.literal("当前贴图 " + textureLabel(textureSlot) + next)));
                }
                button("动作 " + available.size(), x + w - 32 - actionsWidth, y, actionsWidth, this::toggleActions)
                        .active = !available.isEmpty();
                button("恢复原版", x, y + 23, third, () -> choose(new Choice("", 0, selection.firstPersonArm)));
                button("重新加载", x + third + 2, y + 23, w - 2 * third - 4, () -> choose(selection)).active = !selection.model.isEmpty();
                if (offerBottom) {
                    if (offerSync) {
                        int half = (w - 2) / 2;
                        button("本服同步  " + (sync.enabled() ? "开" : "关"), x, y + 46, half, () -> {
                            message(sync.enable(!sync.enabled()));
                            rebuildWidgets();
                        }).setTooltip(Tooltip.create(Component.literal("仅与本服开启同步的玩家交换模型标识和显示状态\n双方需自行安装同一模型，设置按服务器保存")));
                        button("第一人称手  " + (selection.showFirstPersonArm() ? "开" : "关"), x + half + 2, y + 46, w - half - 2, () -> {
                            setFirstPersonArm(!selection.showFirstPersonArm());
                            rebuildWidgets();
                        }).setTooltip(Tooltip.create(Component.literal("控制第一人称是否渲染自定义模型手臂\n无专用手臂模型时回退主模型手臂")));
                    } else {
                        button("第一人称手  " + (selection.showFirstPersonArm() ? "开" : "关"), x, y + 46, w, () -> {
                            setFirstPersonArm(!selection.showFirstPersonArm());
                            rebuildWidgets();
                        }).setTooltip(Tooltip.create(Component.literal("控制第一人称是否渲染自定义模型手臂\n无专用手臂模型时回退主模型手臂")));
                    }
                }
            }
            button("完成", x + w - third, y + 23, third, this::onClose);
        }

        @Override public void extractRenderState(GuiGraphicsExtractor gui, int mx, int my, float partial) {
            super.extractRenderState(gui, mx, my, partial);
            String suffix = "   " + (page + 1) + "/" + pages;
            int maxWidth = Math.min(264, width - 12);
            gui.centeredText(font, font.plainSubstrByWidth(heading, maxWidth - font.width(suffix)) + suffix,
                    width / 2, top + 6, -1);
            gui.centeredText(font, font.plainSubstrByWidth(footer, maxWidth), width / 2, height - top - 13, 0xffcccccc);
        }
    }

    private void commands(RegisterClientCommandsEvent e) {
        e.getDispatcher().register(literal("openysm")
                .executes(c -> message("menu | list | use <模型名> | texture <序号或原名> | hand [on|off] | reload | off\n"
                        + "actions | play <动作名或 ID> | stop | reset | option <cfg编号> <值> | var <变量名> <值>\n"
                        + "sync [on|off|refresh]"))
                .then(literal("hand").executes(c -> message("第一人称手臂当前为" + (selection.showFirstPersonArm() ? "开启" : "关闭") + handDetail()))
                        .then(literal("on").executes(c -> setFirstPersonArm(true)))
                        .then(literal("off").executes(c -> setFirstPersonArm(false))))
                .then(literal("sync").executes(c -> message(sync.status()))
                        .then(literal("on").executes(c -> message(sync.enable(true))))
                        .then(literal("off").executes(c -> message(sync.enable(false))))
                        .then(literal("refresh").executes(c -> message(sync.refresh()))))
                .then(literal("menu").executes(c -> {
                    Minecraft.getInstance().schedule(() -> Minecraft.getInstance().gui.setScreen(new Selector()));
                    return 1;
                }))
                .then(literal("list").executes(c -> message(String.join("、", models()))))
                .then(literal("actions").executes(c -> listActions()))
                .then(literal("play").then(argument("action", StringArgumentType.greedyString())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(actionSuggestions(), b))
                        .executes(c -> play(StringArgumentType.getString(c, "action")))))
                .then(literal("stop").executes(c -> stop()))
                .then(literal("reset").executes(c -> reset()))
                .then(literal("option").then(argument("id", StringArgumentType.word())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(optionSuggestions(), b))
                        .then(argument("value", FloatArgumentType.floatArg())
                                .executes(c -> option(StringArgumentType.getString(c, "id"),
                                        FloatArgumentType.getFloat(c, "value"))))))
                .then(literal("var").then(argument("name", StringArgumentType.string())
                        .then(argument("value", FloatArgumentType.floatArg(-10000, 10000))
                                .executes(c -> setVariable(StringArgumentType.getString(c, "name"),
                                        FloatArgumentType.getFloat(c, "value"))))))
                .then(literal("off").executes(c -> select(new Choice("", 0, selection.firstPersonArm), true)))
                .then(literal("reload").executes(c -> select(selection, true)))
                .then(literal("use").then(argument("model", StringArgumentType.greedyString())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(models(), b))
                        .executes(c -> select(new Choice(StringArgumentType.getString(c, "model"), 0, selection.firstPersonArm), true))))
                .then(literal("texture")
                        .executes(c -> message(avatar == null ? "请先选择模型" : "当前贴图 " + textureLabel(textureSlot)))
                        .then(argument("slot", StringArgumentType.greedyString())
                                .suggests((c, b) -> SharedSuggestionProvider.suggest(textureSuggestions(), b))
                                .executes(c -> selectTexture(StringArgumentType.getString(c, "slot"))))));
    }
}
