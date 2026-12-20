package dev.abotmaker.ramblerenhancements;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Dialogs for creating and editing per-app Voice Translation rules and Dynamic Templates (BYOK).
 */
final class RamblerPostDictationDialogs {
    interface TranslationRuleConsumer {
        void accept(RamblerPostDictationByok.TranslationRule rule);
    }

    interface TemplateConsumer {
        void accept(RamblerPostDictationByok.DynamicTemplate template);
    }

    interface CustomPromptConsumer {
        void accept(RamblerPostDictationByok.CustomPrompt prompt);
    }

    private static final String[] STYLE_VALUES = {
            RamblerPostDictationByok.STYLE_NATURAL,
            RamblerPostDictationByok.STYLE_CASUAL,
            RamblerPostDictationByok.STYLE_PROFESSIONAL
    };

    private static final String[] COMMON_LANGUAGES = {
            "English", "Spanish", "French", "German", "Hindi", "Portuguese",
            "Japanese", "Korean", "Chinese (Simplified)", "Arabic", "Russian", "Ukrainian"
    };

    private RamblerPostDictationDialogs() {
    }

    static String styleLabel(Activity activity, String style) {
        String norm = RamblerPostDictationByok.normalizeStyle(style);
        if (RamblerPostDictationByok.STYLE_CASUAL.equals(norm)) {
            return RamblerText.get(activity, R.string.rambler_pd_style_casual);
        }
        if (RamblerPostDictationByok.STYLE_PROFESSIONAL.equals(norm)) {
            return RamblerText.get(activity, R.string.rambler_pd_style_professional);
        }
        return RamblerText.get(activity, R.string.rambler_pd_style_natural);
    }

    static void showTranslationRuleEditorDialog(
            Activity activity,
            RamblerPostDictationByok.TranslationRule existing,
            List<RamblerCustomInstructionRules.AppEntry> installedApps,
            Map<String, String> labels,
            TranslationRuleConsumer onSave,
            Runnable onDelete) {
        RamblerWaveformDialogs.Palette pal = RamblerWaveformDialogs.palette(activity);
        boolean isEdit = existing != null;

        final List<String> selectedPackages = new ArrayList<String>();
        if (isEdit) {
            selectedPackages.addAll(existing.packages);
        }
        final String[] selectedStyle = {
                isEdit ? existing.style : RamblerPostDictationByok.STYLE_NATURAL
        };

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 4));

        TextView langLabel = fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_tr_lang_label));
        form.addView(langLabel);

        EditText langInput = new EditText(activity);
        langInput.setHint(RamblerText.get(activity, R.string.rambler_pd_tr_lang_hint));
        langInput.setSingleLine(true);
        langInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        if (isEdit) {
            langInput.setText(existing.targetLanguage);
        }
        form.addView(langInput, matchWrap());

        // Quick language suggestion row
        android.widget.HorizontalScrollView chipScroll =
                new android.widget.HorizontalScrollView(activity);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(activity);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String lang : COMMON_LANGUAGES) {
            TextView chip = RamblerUiKit.createPillButton(activity, lang, false, pal, () -> {
                langInput.setText(lang);
                langInput.setSelection(lang.length());
            });
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            chip.setPadding(dp(activity, 10), dp(activity, 5), dp(activity, 10), dp(activity, 5));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.rightMargin = dp(activity, 6);
            chipRow.addView(chip, cp);
        }
        chipScroll.addView(chipRow);
        LinearLayout.LayoutParams scLp = matchWrap();
        scLp.topMargin = dp(activity, 6);
        scLp.bottomMargin = dp(activity, 12);
        form.addView(chipScroll, scLp);

        TextView styleLabel = fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_tr_style_label));
        form.addView(styleLabel);

        String[] styleLabels = new String[STYLE_VALUES.length];
        for (int i = 0; i < STYLE_VALUES.length; i++) {
            styleLabels[i] = styleLabel(activity, STYLE_VALUES[i]);
        }
        RamblerUiKit.InlineChipGroup styleChips = RamblerUiKit.createInlineChoiceChips(
                activity,
                STYLE_VALUES,
                styleLabels,
                null,
                selectedStyle[0],
                chosen -> selectedStyle[0] = chosen);
        LinearLayout.LayoutParams styleLp = matchWrap();
        styleLp.bottomMargin = dp(activity, 12);
        form.addView(styleChips.view, styleLp);

        TextView appsSummary = new TextView(activity);
        appsSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        appsSummary.setTextColor(pal.secondary);
        appsSummary.setText(formatAppsScope(activity, selectedPackages, labels));
        form.addView(appsSummary, matchWrap());

        TextView pickAppsBtn = RamblerUiKit.createPillButton(
                activity,
                RamblerText.get(activity, R.string.rambler_pd_tr_pick_apps),
                false,
                pal,
                () -> RamblerAppRuleDialogs.showAppPickerDialog(
                        activity,
                        RamblerText.get(activity, R.string.rambler_pd_tr_pick_apps_title),
                        RamblerText.get(activity, R.string.rambler_pd_tr_pick_apps_sub),
                        selectedPackages,
                        installedApps,
                        picked -> {
                            selectedPackages.clear();
                            selectedPackages.addAll(picked);
                            appsSummary.setText(formatAppsScope(activity, selectedPackages, labels));
                        }));
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pickLp.topMargin = dp(activity, 6);
        pickLp.bottomMargin = dp(activity, 10);
        form.addView(pickAppsBtn, pickLp);

        CheckBox bilingualCheck = new CheckBox(activity);
        bilingualCheck.setText(RamblerText.get(activity, R.string.rambler_pd_tr_bilingual));
        bilingualCheck.setTextColor(pal.primary);
        bilingualCheck.setChecked(isEdit && existing.bilingual);
        form.addView(bilingualCheck, matchWrap());

        CheckBox enabledCheck = new CheckBox(activity);
        enabledCheck.setText(RamblerText.get(activity, R.string.rambler_pd_common_enabled));
        enabledCheck.setTextColor(pal.primary);
        enabledCheck.setChecked(!isEdit || existing.enabled);
        form.addView(enabledCheck, matchWrap());

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(form);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(RamblerText.get(
                        activity,
                        isEdit ? R.string.rambler_pd_tr_edit_title
                                : R.string.rambler_pd_tr_add_title))
                .setView(scroll)
                .setNegativeButton(RamblerText.get(activity, R.string.rambler_common_cancel), null)
                .setPositiveButton(RamblerText.get(activity, R.string.rambler_common_save), null);
        if (isEdit && onDelete != null) {
            builder.setNeutralButton(
                    RamblerText.get(activity, R.string.rambler_common_delete),
                    (d, w) -> onDelete.run());
        }

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String lang = langInput.getText().toString().trim();
            if (lang.isEmpty()) {
                Toast.makeText(
                        activity,
                        RamblerText.get(activity, R.string.rambler_pd_tr_err_no_lang),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String id = isEdit ? existing.id : ("tr_" + System.currentTimeMillis());
            RamblerPostDictationByok.TranslationRule rule =
                    new RamblerPostDictationByok.TranslationRule(
                            id,
                            selectedPackages,
                            lang,
                            selectedStyle[0],
                            bilingualCheck.isChecked(),
                            enabledCheck.isChecked());
            onSave.accept(rule);
            dialog.dismiss();
        }));
        dialog.show();
    }

    static void showCustomPromptEditorDialog(
            Activity activity,
            RamblerPostDictationByok.CustomPrompt existing,
            List<RamblerCustomInstructionRules.AppEntry> installedApps,
            Map<String, String> labels,
            CustomPromptConsumer onSave,
            Runnable onDelete) {
        RamblerWaveformDialogs.Palette pal = RamblerWaveformDialogs.palette(activity);
        boolean isEdit = existing != null;

        final List<String> selectedPackages = new ArrayList<String>();
        if (isEdit) {
            selectedPackages.addAll(existing.packages);
        }

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 4));

        form.addView(fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_cp_name_label)));
        EditText nameInput = new EditText(activity);
        nameInput.setHint(RamblerText.get(activity, R.string.rambler_pd_cp_name_hint));
        nameInput.setSingleLine(true);
        if (isEdit) {
            nameInput.setText(existing.name);
        }
        form.addView(nameInput, matchWrap());

        form.addView(fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_cp_prompt_label)));
        EditText promptInput = new EditText(activity);
        promptInput.setHint(RamblerText.get(activity, R.string.rambler_pd_cp_prompt_hint));
        promptInput.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        promptInput.setMinLines(4);
        promptInput.setGravity(Gravity.TOP | Gravity.START);
        if (isEdit) {
            promptInput.setText(existing.prompt);
        }
        form.addView(promptInput, matchWrap());

        form.addView(fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_cp_trigger_label)));
        EditText triggerInput = new EditText(activity);
        triggerInput.setHint(RamblerText.get(activity, R.string.rambler_pd_cp_trigger_hint));
        triggerInput.setSingleLine(true);
        if (isEdit) {
            triggerInput.setText(existing.trigger);
        }
        form.addView(triggerInput, matchWrap());

        TextView appsSummary = new TextView(activity);
        appsSummary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        appsSummary.setTextColor(pal.secondary);
        appsSummary.setText(formatAppsScope(activity, selectedPackages, labels));
        LinearLayout.LayoutParams appSumLp = matchWrap();
        appSumLp.topMargin = dp(activity, 10);
        form.addView(appsSummary, appSumLp);

        TextView pickAppsBtn = RamblerUiKit.createPillButton(
                activity,
                RamblerText.get(activity, R.string.rambler_pd_cp_pick_apps),
                false,
                pal,
                () -> RamblerAppRuleDialogs.showAppPickerDialog(
                        activity,
                        RamblerText.get(activity, R.string.rambler_pd_cp_pick_apps_title),
                        RamblerText.get(activity, R.string.rambler_pd_cp_pick_apps_sub),
                        selectedPackages,
                        installedApps,
                        picked -> {
                            selectedPackages.clear();
                            selectedPackages.addAll(picked);
                            appsSummary.setText(formatAppsScope(activity, selectedPackages, labels));
                        }));
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pickLp.topMargin = dp(activity, 6);
        pickLp.bottomMargin = dp(activity, 10);
        form.addView(pickAppsBtn, pickLp);

        CheckBox enabledCheck = new CheckBox(activity);
        enabledCheck.setText(RamblerText.get(activity, R.string.rambler_pd_common_enabled));
        enabledCheck.setTextColor(pal.primary);
        enabledCheck.setChecked(!isEdit || existing.enabled);
        form.addView(enabledCheck, matchWrap());

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(form);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(RamblerText.get(
                        activity,
                        isEdit ? R.string.rambler_pd_cp_edit_title
                                : R.string.rambler_pd_cp_add_title))
                .setView(scroll)
                .setNegativeButton(RamblerText.get(activity, R.string.rambler_common_cancel), null)
                .setPositiveButton(RamblerText.get(activity, R.string.rambler_common_save), null);
        if (isEdit && onDelete != null) {
            builder.setNeutralButton(
                    RamblerText.get(activity, R.string.rambler_common_delete),
                    (d, w) -> onDelete.run());
        }

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String prompt = promptInput.getText().toString().trim();
            String trigger = triggerInput.getText().toString().trim();
            String name = nameInput.getText().toString().trim();
            if (prompt.isEmpty()) {
                Toast.makeText(
                        activity,
                        RamblerText.get(activity, R.string.rambler_pd_cp_err_no_prompt),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String id = isEdit ? existing.id : ("cp_" + System.currentTimeMillis());
            RamblerPostDictationByok.CustomPrompt cp =
                    new RamblerPostDictationByok.CustomPrompt(
                            id,
                            name.isEmpty() ? (trigger.isEmpty() ? "Custom prompt" : trigger) : name,
                            prompt,
                            trigger,
                            selectedPackages,
                            enabledCheck.isChecked());
            onSave.accept(cp);
            dialog.dismiss();
        }));
        dialog.show();
    }

    static void showTemplateEditorDialog(
            Activity activity,
            RamblerPostDictationByok.DynamicTemplate existing,
            TemplateConsumer onSave,
            Runnable onDelete) {
        RamblerWaveformDialogs.Palette pal = RamblerWaveformDialogs.palette(activity);
        boolean isEdit = existing != null;

        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 4));

        form.addView(fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_tpl_name_label)));
        EditText nameInput = new EditText(activity);
        nameInput.setHint(RamblerText.get(activity, R.string.rambler_pd_tpl_name_hint));
        nameInput.setSingleLine(true);
        if (isEdit) {
            nameInput.setText(existing.name);
        }
        form.addView(nameInput, matchWrap());

        form.addView(fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_tpl_trigger_label)));
        EditText triggerInput = new EditText(activity);
        triggerInput.setHint(RamblerText.get(activity, R.string.rambler_pd_tpl_trigger_hint));
        triggerInput.setSingleLine(true);
        if (isEdit) {
            triggerInput.setText(existing.trigger);
        }
        form.addView(triggerInput, matchWrap());

        form.addView(fieldLabel(activity, pal,
                RamblerText.get(activity, R.string.rambler_pd_tpl_body_label)));
        EditText bodyInput = new EditText(activity);
        bodyInput.setHint(RamblerText.get(activity, R.string.rambler_pd_tpl_body_hint));
        bodyInput.setInputType(
                InputType.TYPE_CLASS_TEXT
                        | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        bodyInput.setMinLines(5);
        bodyInput.setGravity(Gravity.TOP | Gravity.START);
        if (isEdit) {
            bodyInput.setText(existing.templateBody);
        }
        form.addView(bodyInput, matchWrap());

        CheckBox blankCheck = new CheckBox(activity);
        blankCheck.setText(RamblerText.get(activity, R.string.rambler_pd_tpl_keep_blank));
        blankCheck.setTextColor(pal.primary);
        blankCheck.setChecked(!isEdit || existing.keepMissingBlank);
        form.addView(blankCheck, matchWrap());

        CheckBox enabledCheck = new CheckBox(activity);
        enabledCheck.setText(RamblerText.get(activity, R.string.rambler_pd_common_enabled));
        enabledCheck.setTextColor(pal.primary);
        enabledCheck.setChecked(!isEdit || existing.enabled);
        form.addView(enabledCheck, matchWrap());

        ScrollView scroll = new ScrollView(activity);
        scroll.addView(form);

        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle(RamblerText.get(
                        activity,
                        isEdit ? R.string.rambler_pd_tpl_edit_title
                                : R.string.rambler_pd_tpl_add_title))
                .setView(scroll)
                .setNegativeButton(RamblerText.get(activity, R.string.rambler_common_cancel), null)
                .setPositiveButton(RamblerText.get(activity, R.string.rambler_common_save), null);
        if (isEdit && onDelete != null) {
            builder.setNeutralButton(
                    RamblerText.get(activity, R.string.rambler_common_delete),
                    (d, w) -> onDelete.run());
        }

        AlertDialog dialog = builder.create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String trigger = triggerInput.getText().toString().trim();
            String body = bodyInput.getText().toString();
            String name = nameInput.getText().toString().trim();
            if (trigger.isEmpty() || body.trim().isEmpty()) {
                Toast.makeText(
                        activity,
                        RamblerText.get(activity, R.string.rambler_pd_tpl_err_required),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String id = isEdit ? existing.id : ("tpl_" + System.currentTimeMillis());
            RamblerPostDictationByok.DynamicTemplate tpl =
                    new RamblerPostDictationByok.DynamicTemplate(
                            id,
                            name.isEmpty() ? trigger : name,
                            trigger,
                            body,
                            blankCheck.isChecked(),
                            enabledCheck.isChecked());
            onSave.accept(tpl);
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static String formatAppsScope(
            Activity activity, List<String> packages, Map<String, String> labels) {
        if (packages.isEmpty()) {
            return RamblerText.get(activity, R.string.rambler_pd_tr_scope_all);
        }
        return RamblerCustomInstructionRules.formatPackageList(activity, packages, labels, 3);
    }

    private static TextView fieldLabel(
            Activity activity, RamblerWaveformDialogs.Palette pal, String text) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(pal.secondary);
        LinearLayout.LayoutParams lp = matchWrap();
        lp.topMargin = dp(activity, 8);
        lp.bottomMargin = dp(activity, 2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private static int dp(Activity activity, float value) {
        float density = activity.getResources().getDisplayMetrics().density;
        return Math.round(value * density);
    }
}
