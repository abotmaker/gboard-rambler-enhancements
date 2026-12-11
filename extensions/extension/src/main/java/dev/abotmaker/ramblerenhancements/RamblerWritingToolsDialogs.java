package dev.abotmaker.ramblerenhancements;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * Dialogs for creating and editing saved AI Write ("Describe your edit") custom instructions.
 */
final class RamblerWritingToolsDialogs {
    interface PromptSavedCallback {
        void onSaved(RamblerWritingToolsPrompts.SavedPrompt saved);
    }

    private RamblerWritingToolsDialogs() {
    }

    static void showPromptEditorDialog(
            Activity activity,
            RamblerWritingToolsPrompts.SavedPrompt existing,
            PromptSavedCallback onSave,
            Runnable onDelete) {
        RamblerWaveformDialogs.Palette pal = RamblerWaveformDialogs.palette(activity);
        int dp = RamblerUiKit.dp(activity, 1);

        ScrollView scroll = new ScrollView(activity);
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp * 20, dp * 12, dp * 20, dp * 6);
        scroll.addView(container, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView labelHeader = new TextView(activity);
        labelHeader.setText("Chip label (optional)");
        labelHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        labelHeader.setTypeface(Typeface.DEFAULT_BOLD);
        labelHeader.setTextColor(pal.accent);
        container.addView(labelHeader);

        EditText labelInput = new EditText(activity);
        labelInput.setHint("e.g. Formal French (auto-generated if blank)");
        labelInput.setSingleLine(true);
        labelInput.setText(existing == null ? "" : existing.displayLabel());
        container.addView(labelInput);

        TextView instrHeader = new TextView(activity);
        instrHeader.setText("Edit instruction");
        instrHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        instrHeader.setTypeface(Typeface.DEFAULT_BOLD);
        instrHeader.setTextColor(pal.accent);
        LinearLayout.LayoutParams instrHeaderLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        instrHeaderLp.topMargin = dp * 12;
        container.addView(instrHeader, instrHeaderLp);

        EditText instrInput = new EditText(activity);
        instrInput.setHint("e.g. Rewrite in polite, concise English and fix grammar");
        instrInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        instrInput.setMinLines(3);
        instrInput.setMaxLines(7);
        instrInput.setText(existing == null ? "" : existing.instruction);
        container.addView(instrInput);

        android.widget.CheckBox showInMainCheck = new android.widget.CheckBox(activity);
        showInMainCheck.setText("Show on AI Rewrite bar");
        showInMainCheck.setTextColor(pal.primary);
        showInMainCheck.setChecked(existing == null || existing.showInMainPanel);
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        checkLp.topMargin = dp * 10;
        container.addView(showInMainCheck, checkLp);

        if (existing == null) {
            List<RamblerUiKit.TemplateChip> chips = new ArrayList<RamblerUiKit.TemplateChip>();
            for (RamblerWritingToolsPrompts.StarterTemplate tmpl
                    : RamblerWritingToolsPrompts.STARTER_TEMPLATES) {
                chips.add(new RamblerUiKit.TemplateChip(
                        tmpl.label, tmpl.label + "|" + tmpl.instruction));
            }
            RamblerUiKit.addStarterTemplateStrip(
                    activity,
                    container,
                    "Starter prompts",
                    chips,
                    chip -> {
                        int sep = chip.value.indexOf('|');
                        String lbl = sep >= 0 ? chip.value.substring(0, sep) : chip.label;
                        String instr = sep >= 0 ? chip.value.substring(sep + 1) : chip.value;
                        labelInput.setText(lbl);
                        labelInput.setSelection(lbl.length());
                        instrInput.setText(instr);
                        instrInput.setSelection(instr.length());
                    });
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(existing == null ? "Add AI Write prompt" : "Edit AI Write prompt")
                .setView(scroll)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Save", null);

        if (existing != null && onDelete != null) {
            builder.setNeutralButton("Delete", (d, w) -> onDelete.run());
        }

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String instr = instrInput.getText() == null
                            ? ""
                            : instrInput.getText().toString().trim();
                    if (instr.isEmpty()) {
                        Toast.makeText(
                                activity,
                                "Enter an edit instruction first.",
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String lbl = labelInput.getText() == null
                            ? ""
                            : labelInput.getText().toString().trim();
                    RamblerWritingToolsPrompts.SavedPrompt saved =
                            RamblerWritingToolsPrompts.upsertPrompt(
                                    activity,
                                    existing == null ? null : existing.id,
                                    lbl,
                                    instr,
                                    showInMainCheck.isChecked());
                    dialog.dismiss();
                    if (saved != null && onSave != null) {
                        onSave.onSaved(saved);
                    }
                }));
        dialog.show();
    }
}
