package dev.runrender.runtime.client;

import dev.runrender.model.SkillDefinition;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.Font;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** Edits only the selected asset's local preview while the world remains visible. */
final class VdfParameterScreen {
    final List<AbstractWidget> widgets = new ArrayList<>();
    private final VdfWorkbenchScreen workbench;
    private final Editor editor;
    private final List<SkillDefinition.ParamSpec> parameters;
    private int index;
    private VdfWorkbenchLayout layout;
    private EditBox value;
    private Button apply, reset, saveA, saveB, loadA, loadB;
    private String error, notice;

    VdfParameterScreen(VdfWorkbenchScreen workbench, Identifier asset, SkillDefinition definition, VfxPlayback preview) {
        this.workbench = workbench;
        editor = new Editor(asset, definition, preview);
        parameters = List.copyOf(definition.params().values());
    }

    void init(VdfWorkbenchLayout layout, Font font) {
        this.layout = layout;
        String draft = value == null ? null : value.getValue();
        widgets.clear();
        int x = layout.popInnerX(), w = layout.popInnerWidth();
        button("Xong", x + w - 42, 0, 42, workbench::closeParameters);
        button("‹", x, 1, 20, () -> select(index - 1)).active = parameters.size() > 1;
        button("›", x + w - 20, 1, 20, () -> select(index + 1)).active = parameters.size() > 1;
        value = new EditBox(font, x, layout.paramRow(2), w - 56, layout.paramButtonHeight(),
                Component.literal("Giá trị tham số"));
        widgets.add(value);
        value.setMaxLength(48);
        apply = button("Áp dụng", x + w - 53, 2, 53, this::applyValue);
        reset = button("Mặc định", x, 3, w, () -> commit(parameters.get(index).defaultValue()));
        int half = (w - 4) / 2;
        saveA = presetButton("Lưu A", x, 4, half, WorkbenchParamPresets.Slot.A, true);
        saveB = presetButton("Lưu B", x + half + 4, 4, w - half - 4, WorkbenchParamPresets.Slot.B, true);
        loadA = presetButton("Dùng A", x, 5, half, WorkbenchParamPresets.Slot.A, false);
        loadB = presetButton("Dùng B", x + half + 4, 5, w - half - 4, WorkbenchParamPresets.Slot.B, false);
        value.setResponder(ignored -> {
            error = notice = null;
            updateButtons();
        });
        select(index);
        if (draft != null) value.setValue(draft);
    }

    private Button button(String label, int x, int row, int width, Runnable action) {
        var button = new VdfWorkbenchScreen.WorkbenchButton(x, layout.paramRow(row), width,
                layout.paramButtonHeight(), Component.literal(label), b -> action.run(), null);
        widgets.add(button);
        return button;
    }

    private Button presetButton(String label, int x, int row, int w, WorkbenchParamPresets.Slot slot, boolean save) {
        var b = button(label, x, row, w, () -> {
            error = editor.preset(slot, save);
            if (error != null) {
                notice = null;
            } else if (save) {
                notice = "Đã lưu bộ " + slot + " cho VDF này";
                updateButtons();
            } else {
                select(index);
                notice = "Đang dùng bộ " + slot;
            }
        });
        workbench.setTip(b, save
                ? "Lưu toàn bộ tham số đã áp dụng. Lưu lại sẽ ghi đè ô này."
                : "Dùng tham số đã lưu tại pha và thời điểm hiện tại.");
        return b;
    }

    private void select(int next) {
        index = Math.floorMod(next, parameters.size());
        var spec = parameters.get(index);
        workbench.setTip(value, spec.name());
        value.setValue(Double.toString(editor.currentValue(spec)));
        error = notice = null;
        updateButtons();
    }

    private double enteredValue() {
        try {
            return Double.parseDouble(value.getValue().strip().replace(',', '.'));
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    private void updateButtons() {
        var spec = parameters.get(index);
        double entered = enteredValue();
        boolean valid = Double.isFinite(entered) && entered >= spec.min() && entered <= spec.max();
        double current = editor.currentValue(spec);
        apply.active = valid && entered != current;
        reset.active = current != spec.defaultValue() || entered != spec.defaultValue();
        // Never replace an uncommitted edit by switching presets.
        boolean clean = valid && entered == current;
        saveA.active = saveB.active = clean;
        loadA.active = clean && ClientVfxManager.hasWorkbenchPreset(editor.asset, WorkbenchParamPresets.Slot.A);
        loadB.active = clean && ClientVfxManager.hasWorkbenchPreset(editor.asset, WorkbenchParamPresets.Slot.B);
        value.setTextColor(valid ? 0xFFE6F1FF : 0xFFFF9F9F);
    }

    private void applyValue() {
        if (apply.active) commit(enteredValue());
    }

    private void commit(double number) {
        error = editor.commit(parameters.get(index), number);
        if (error == null) select(index);
        else notice = null;
    }

    /** Parameter and preset actions share this editor for the lifetime of one open screen. */
    static final class Editor {
        static final String REOPEN = "Mở lại Tham số để cập nhật";
        private final Identifier asset;
        private final boolean resume;
        private SkillDefinition definition;
        private VfxPlayback preview;
        private boolean closed;

        Editor(Identifier asset, SkillDefinition definition, VfxPlayback preview) {
            this.asset = asset;
            this.definition = definition;
            this.preview = preview;
            resume = preview != null && !preview.isPaused();
            if (resume) preview.setPaused(true);
        }

        double currentValue(SkillDefinition.ParamSpec spec) {
            return ClientVfxManager.workbenchParamValue(asset, definition, spec);
        }

        private boolean isCurrent() {
            // A draft is valid only while it remains a draft. Local IDs survive preview replacement.
            if (closed || !asset.equals(ClientVfxManager.getSelectedAsset())
                    || ClientVfxManager.selectedPlayback() != preview) return false;
            var entry = VdfAssetCatalog.entry(asset);
            if (entry == null || !entry.isValid()) return false;
            if (definition != entry.definition()) {
                // Compare only on an edit after this asset was reparsed. If the raw models compare
                // equal, use the latest one; otherwise do not infer compatibility from parameter names.
                if (!definition.equals(entry.definition())) return false;
                definition = entry.definition();
            }
            return true;
        }

        String commit(SkillDefinition.ParamSpec spec, double number) {
            if (!isCurrent()) return REOPEN;
            if (!ClientVfxManager.applyWorkbenchParam(asset, definition, preview, spec.name(), number)) {
                return "Giá trị này không phát được ở khung hiện tại";
            }
            adoptReplacement();
            return null;
        }

        String preset(WorkbenchParamPresets.Slot slot, boolean save) {
            if (!isCurrent()) return REOPEN;
            if (save) {
                ClientVfxManager.saveWorkbenchPreset(asset, definition, slot);
            } else {
                if (!ClientVfxManager.applyWorkbenchPreset(asset, definition, preview, slot)) {
                    return "Bộ " + slot + " không khớp VDF hoặc pha hiện tại";
                }
                adoptReplacement();
            }
            return null;
        }

        private void adoptReplacement() {
            // Only successful synchronous edits transfer ownership of the pause.
            if (preview != null) preview = ClientVfxManager.localPreview(preview.id());
        }

        void close() {
            if (closed) return;
            closed = true;
            if (resume && preview != null && ClientVfxManager.localPreview(preview.id()) == preview) {
                preview.setPaused(false);
            }
        }
    }

    void draw(GuiGraphicsExtractor g, Font font, int mx, int my) {
        int x = layout.popX(), y = layout.paramY(), w = layout.popWidth();
        var spec = parameters.get(index);
        int offset = (layout.paramButtonHeight() - 8) / 2;
        VdfWorkbenchScreen.drawPanel(g, x, y, w, layout.paramHeight());
        g.text(font, "Tham số VFX", x + 8, layout.paramRow(0) + offset, 0xFFECF4FF);
        g.centeredText(font, font.plainSubstrByWidth(spec.name(), w - 66), x + w / 2,
                layout.paramRow(1) + offset, 0xFFECF4FF);
        String range = "Từ " + spec.min() + " đến " + spec.max();
        String status = error != null ? error : notice != null ? notice : range;
        g.text(font, font.plainSubstrByWidth(status, w - 16),
                x + 8, layout.paramStatusY(), error == null ? 0xFFB0C2D5 : 0xFFFF9F9F);
        if (mx >= x && mx < x + w && my >= layout.paramStatusY() && my < layout.paramRow(3)
                && font.width(status) > w - 16) {
            workbench.tooltip(g, Component.literal(status), mx, my);
        }
    }

    boolean editing() { return value.isFocused(); }

    boolean keyPressed(KeyEvent event) {
        if (editing() && (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)) {
            applyValue();
            return true;
        }
        return false;
    }

    void close() { editor.close(); }
}
