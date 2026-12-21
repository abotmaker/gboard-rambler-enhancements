package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Compact floating pill shown briefly after dictation finishes.
 *
 * <p>Supports both the legacy 1-tap ping-pong undo pill (after automatic AI post-processing) and
 * the opt-in on-demand quick-action bar (up to 3 pinned actions + instant {@code Original}
 * revert), sharing the exact same monochrome pill layout and color palette. Floats over Gboard's
 * keyboard window without mutating Gboard's layout hierarchy or depending on Android Toast
 * notifications.</p>
 */
final class RamblerPostDictationUndoChip {
    static final long AUTO_DISMISS_MS = 7000L;
    private static final long SHOW_ANIM_MS = 170L;
    private static final long HIDE_ANIM_MS = 150L;
    private static final String CHIP_TAG = "rambler_post_ai_undo_chip";

    interface ToggleAction {
        /**
         * Performs the editor ping-pong swap.
         *
         * @return {@code true} if the swap succeeded; {@code false} if the cursor moved or the
         *         field changed and the chip should dismiss without modifying text.
         */
        boolean run();
    }

    static final class ChipItem {
        final String id;
        final String label;

        ChipItem(String id, String label) {
            this.id = id;
            this.label = label == null ? "" : label;
        }
    }

    interface ActionCallback {
        void onSelectChip(String chipId);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<View> keyboardViewRef;
    private static volatile WeakReference<View> fallbackHostRef;
    private static WeakReference<ViewGroup> activeHostRef;
    private static WeakReference<View> activeChipRef;
    private static volatile String activeBusyId;
    private static Runnable dismissRunnable;
    private static Runnable onDismissCallback;
    private static boolean showingOriginalState;

    private RamblerPostDictationUndoChip() {
    }

    static void rememberKeyboardView(View view) {
        if (view != null) {
            keyboardViewRef = new WeakReference<View>(view);
        }
    }

    static void rememberFallbackHost(View view) {
        if (view != null) {
            fallbackHostRef = new WeakReference<View>(view);
        }
    }

    static void show(
            final Context context,
            final boolean initialShowingOriginal,
            final ToggleAction onToggle,
            final Runnable onDismiss) {
        if (context == null || onToggle == null) {
            return;
        }
        MAIN.post(() -> showOnMain(context, initialShowingOriginal, onToggle, onDismiss));
    }

    static void showActionBar(
            final Context context,
            final List<ChipItem> chips,
            final String activeId,
            final String busyId,
            final boolean showOriginal,
            final String autoResumeLabel,
            final ActionCallback callback,
            final Runnable onDismiss) {
        if (context == null || callback == null) {
            return;
        }
        MAIN.post(() -> showActionBarOnMain(
                context, chips, activeId, busyId, showOriginal, autoResumeLabel, callback, onDismiss));
    }

    static void onKeyboardKeyTouchDown(View keyboardView, MotionEvent event) {
        View chip = activeChipRef != null ? activeChipRef.get() : null;
        if (chip == null || activeBusyId != null) {
            return;
        }
        if (event != null) {
            try {
                int[] loc = new int[2];
                chip.getLocationOnScreen(loc);
                float rx = event.getRawX();
                float ry = event.getRawY();
                if (rx >= loc[0] && rx <= loc[0] + chip.getWidth()
                        && ry >= loc[1] && ry <= loc[1] + chip.getHeight()) {
                    return;
                }
            } catch (Throwable ignored) {
                // Fall through to dismiss check.
            }
        } else if (activeHostRef != null && activeHostRef.get() == keyboardView) {
            return;
        }
        dismiss();
    }

    static void dismiss() {
        MAIN.post(() -> dismissOnMain(false, true));
    }

    static void clearForTesting() {
        cancelTimer();
        activeHostRef = null;
        activeChipRef = null;
        activeBusyId = null;
        keyboardViewRef = null;
        fallbackHostRef = null;
        onDismissCallback = null;
        showingOriginalState = false;
    }

    private static void showActionBarOnMain(
            Context context,
            List<ChipItem> chips,
            String activeId,
            String busyId,
            boolean showOriginal,
            String autoResumeLabel,
            ActionCallback callback,
            Runnable onDismiss) {
        View anchor = pickAttachedView(keyboardViewRef);
        if (anchor == null) {
            anchor = pickAttachedView(fallbackHostRef);
        }
        FrameLayout host = findOverlayFrame(anchor);
        if (host == null || anchor == null) {
            return;
        }

        final Context uiCtx = host.getContext() != null ? host.getContext() : context;
        final float density = uiCtx.getResources().getDisplayMetrics().density;
        final boolean darkTheme = isDarkKeyboard(anchor);

        LinearLayout pill = null;
        View existingChip = activeChipRef != null ? activeChipRef.get() : null;
        ViewGroup existingHost = activeHostRef != null ? activeHostRef.get() : null;
        boolean reusing = false;
        if (existingChip instanceof LinearLayout && existingHost == host && existingChip.isAttachedToWindow()) {
            pill = (LinearLayout) existingChip;
            pill.animate().cancel();
            pill.setAlpha(1f);
            pill.setTranslationY(0f);
            reusing = true;
        } else {
            dismissOnMain(false, false);
            View stale = host.findViewWithTag(CHIP_TAG);
            if (stale != null) {
                host.removeView(stale);
            }
            pill = createPillContainer(uiCtx, density, darkTheme);
        }

        populateActionPill(
                pill, uiCtx, density, darkTheme,
                chips, activeId, busyId, showOriginal, autoResumeLabel, callback, onDismiss);

        if (!reusing) {
            int topMargin = computeTopMargin(host, anchor, density);
            int hMargin = Math.round(8f * density);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            lp.topMargin = topMargin;
            lp.leftMargin = hMargin;
            lp.rightMargin = hMargin;

            pill.setAlpha(0f);
            pill.setTranslationY(-8f * density);
            host.addView(pill, lp);

            pill.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View v) {
                }

                @Override
                public void onViewDetachedFromWindow(View v) {
                    if (activeChipRef != null && activeChipRef.get() == v) {
                        cancelTimer();
                        activeChipRef = null;
                        activeHostRef = null;
                        activeBusyId = null;
                    }
                }
            });

            activeHostRef = new WeakReference<ViewGroup>(host);
            activeChipRef = new WeakReference<View>(pill);

            pill.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(SHOW_ANIM_MS)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }

        if (busyId != null) {
            cancelTimer();
        } else {
            scheduleAutoDismiss();
        }
    }

    private static LinearLayout createPillContainer(Context uiCtx, float density, boolean darkTheme) {
        final int bgColor = darkTheme ? 0xEB1B1F27 : 0xF5FFFFFF;
        final int strokeColor = darkTheme ? 0x33FFFFFF : 0x1F000000;

        LinearLayout pill = new LinearLayout(uiCtx);
        pill.setTag(CHIP_TAG);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setElevation(12f * density);
        pill.setClickable(true);
        pill.setFocusable(false);

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setShape(GradientDrawable.RECTANGLE);
        pillBg.setCornerRadius(999f * density);
        pillBg.setColor(bgColor);
        pillBg.setStroke(Math.max(1, Math.round(1f * density)), strokeColor);
        pill.setBackground(pillBg);
        return pill;
    }

    private static void populateActionPill(
            LinearLayout pill,
            Context uiCtx,
            float density,
            boolean darkTheme,
            List<ChipItem> chips,
            String activeId,
            String busyId,
            boolean showOriginal,
            String autoResumeLabel,
            ActionCallback callback,
            Runnable onDismiss) {
        final int fgColor = darkTheme ? 0xFFF2F4F8 : 0xFF181B22;
        final int mutedFg = darkTheme ? 0xB3F2F4F8 : 0x99181B22;
        final int dividerColor = darkTheme ? 0x26FFFFFF : 0x18000000;
        final int rippleColor = darkTheme ? 0x26FFFFFF : 0x18000000;
        final int activeBgColor = darkTheme ? 0x1FFFFFFF : 0x12000000;
        final boolean anyBusy = busyId != null;

        pill.removeAllViews();
        activeBusyId = busyId;
        onDismissCallback = onDismiss;

        HorizontalScrollView scroll = new HorizontalScrollView(uiCtx);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(false);

        LinearLayout itemsRow = new LinearLayout(uiCtx);
        itemsRow.setOrientation(LinearLayout.HORIZONTAL);
        itemsRow.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(itemsRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        int itemCount = 0;

        if (showOriginal) {
            TextView origBtn = createChipTextView(
                    uiCtx, density, "\u21BA " + RamblerText.get(uiCtx, R.string.rambler_pd_undo_chip_original),
                    anyBusy ? mutedFg : fgColor, true, rippleColor, 0, false);
            origBtn.setAlpha(anyBusy ? 0.5f : 1f);
            origBtn.setEnabled(!anyBusy);
            origBtn.setOnClickListener(v -> {
                performTick(v);
                callback.onSelectChip(null);
            });
            itemsRow.addView(origBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            itemCount++;
        }

        if (autoResumeLabel != null && !autoResumeLabel.isEmpty()) {
            if (itemCount > 0) {
                itemsRow.addView(createDivider(uiCtx, density, dividerColor), dividerLayoutParams(density));
            }
            TextView resumeBtn = createChipTextView(
                    uiCtx, density, "\u21BB " + autoResumeLabel,
                    anyBusy ? mutedFg : fgColor, itemCount == 0, rippleColor, 0, false);
            resumeBtn.setAlpha(anyBusy ? 0.5f : 1f);
            resumeBtn.setEnabled(!anyBusy);
            resumeBtn.setOnClickListener(v -> {
                performTick(v);
                callback.onSelectChip(RamblerPostDictationByok.AUTO_CHIP_ID);
            });
            itemsRow.addView(resumeBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            itemCount++;
        }

        if (chips != null) {
            for (ChipItem chip : chips) {
                if (chip == null || chip.label.isEmpty()) {
                    continue;
                }
                if (itemCount > 0) {
                    itemsRow.addView(createDivider(uiCtx, density, dividerColor), dividerLayoutParams(density));
                }
                boolean isBusy = chip.id != null && chip.id.equals(busyId);
                boolean isActive = !isBusy && chip.id != null && chip.id.equals(activeId);
                boolean isFirst = itemCount == 0;
                if (isBusy) {
                    LinearLayout busyRow = new LinearLayout(uiCtx);
                    busyRow.setOrientation(LinearLayout.HORIZONTAL);
                    busyRow.setGravity(Gravity.CENTER_VERTICAL);
                    busyRow.setPadding(
                            Math.round((isFirst ? 14f : 12f) * density),
                            Math.round(8f * density),
                            Math.round(12f * density),
                            Math.round(8f * density));
                    busyRow.setBackground(activePillBg(activeBgColor, rippleColor, 999f * density));

                    ProgressBar spinner = new ProgressBar(uiCtx, null, android.R.attr.progressBarStyleSmall);
                    spinner.setIndeterminate(true);
                    spinner.setIndeterminateTintList(ColorStateList.valueOf(fgColor));
                    int spinSize = Math.round(12f * density);
                    LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(spinSize, spinSize);
                    spinLp.rightMargin = Math.round(6f * density);
                    busyRow.addView(spinner, spinLp);

                    TextView busyLabel = new TextView(uiCtx);
                    busyLabel.setText(chip.label);
                    busyLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    busyLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    busyLabel.setTextColor(fgColor);
                    busyLabel.setSingleLine(true);
                    busyRow.addView(busyLabel, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    busyRow.setEnabled(false);
                    itemsRow.addView(busyRow, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                } else {
                    String text = isActive ? ("\u2713 " + chip.label) : chip.label;
                    TextView chipBtn = createChipTextView(
                            uiCtx,
                            density,
                            text,
                            anyBusy ? mutedFg : fgColor,
                            isFirst,
                            rippleColor,
                            activeBgColor,
                            isActive);
                    chipBtn.setAlpha(anyBusy ? 0.5f : 1f);
                    chipBtn.setEnabled(!anyBusy);
                    final String selectedId = chip.id;
                    chipBtn.setOnClickListener(v -> {
                        performTick(v);
                        callback.onSelectChip(selectedId);
                    });
                    itemsRow.addView(chipBtn, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                itemCount++;
            }
        }

        pill.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        pill.addView(createDivider(uiCtx, density, dividerColor), dividerLayoutParams(density));
        pill.addView(createCloseButton(uiCtx, density, mutedFg, rippleColor), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private static TextView createChipTextView(
            Context uiCtx,
            float density,
            String text,
            int textColor,
            boolean isFirst,
            int rippleColor,
            int activeBgColor,
            boolean isActive) {
        TextView btn = new TextView(uiCtx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setTextColor(textColor);
        btn.setSingleLine(true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(
                Math.round((isFirst ? 14f : 12f) * density),
                Math.round(8f * density),
                Math.round(12f * density),
                Math.round(8f * density));
        btn.setBackground(isActive
                ? activePillBg(activeBgColor, rippleColor, 999f * density)
                : pillRipple(rippleColor, 999f * density));
        return btn;
    }

    private static View createDivider(Context uiCtx, float density, int dividerColor) {
        View divider = new View(uiCtx);
        divider.setBackgroundColor(dividerColor);
        return divider;
    }

    private static LinearLayout.LayoutParams dividerLayoutParams(float density) {
        return new LinearLayout.LayoutParams(
                Math.max(1, Math.round(1f * density)), Math.round(16f * density));
    }

    private static TextView createCloseButton(
            Context uiCtx, float density, int mutedFg, int rippleColor) {
        TextView closeBtn = new TextView(uiCtx);
        closeBtn.setText("\u00D7");
        closeBtn.setContentDescription(RamblerText.get(uiCtx, R.string.rambler_pd_undo_chip_dismiss));
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        closeBtn.setTextColor(mutedFg);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(
                Math.round(10f * density),
                Math.round(6f * density),
                Math.round(12f * density),
                Math.round(6f * density));
        closeBtn.setBackground(pillRipple(rippleColor, 999f * density));
        closeBtn.setOnClickListener(v -> dismissOnMain(true, true));
        return closeBtn;
    }

    private static void performTick(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        } catch (Throwable ignored) {
            // Haptics are optional.
        }
    }

    private static void showOnMain(
            Context context,
            boolean initialShowingOriginal,
            ToggleAction onToggle,
            Runnable onDismiss) {
        dismissOnMain(false, false);

        View anchor = pickAttachedView(keyboardViewRef);
        if (anchor == null) {
            anchor = pickAttachedView(fallbackHostRef);
        }
        FrameLayout host = findOverlayFrame(anchor);
        if (host == null || anchor == null) {
            return;
        }

        // Remove any stale chip previously attached to the same host.
        View stale = host.findViewWithTag(CHIP_TAG);
        if (stale != null) {
            host.removeView(stale);
        }

        final Context uiCtx = host.getContext() != null ? host.getContext() : context;
        final float density = uiCtx.getResources().getDisplayMetrics().density;
        final boolean darkTheme = isDarkKeyboard(anchor);

        final int fgColor = darkTheme ? 0xFFF2F4F8 : 0xFF181B22;
        final int mutedFg = darkTheme ? 0xB3F2F4F8 : 0x99181B22;
        final int dividerColor = darkTheme ? 0x26FFFFFF : 0x18000000;
        final int rippleColor = darkTheme ? 0x26FFFFFF : 0x18000000;

        LinearLayout pill = createPillContainer(uiCtx, density, darkTheme);

        showingOriginalState = initialShowingOriginal;
        onDismissCallback = onDismiss;
        activeBusyId = null;

        TextView actionBtn = new TextView(uiCtx);
        actionBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        actionBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        actionBtn.setTextColor(fgColor);
        actionBtn.setSingleLine(true);
        actionBtn.setPadding(
                Math.round(14f * density),
                Math.round(8f * density),
                Math.round(12f * density),
                Math.round(8f * density));
        actionBtn.setGravity(Gravity.CENTER);
        actionBtn.setBackground(pillRipple(rippleColor, 999f * density));
        applyActionLabel(actionBtn, uiCtx, showingOriginalState);
        pill.addView(actionBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pill.addView(createDivider(uiCtx, density, dividerColor), dividerLayoutParams(density));
        pill.addView(createCloseButton(uiCtx, density, mutedFg, rippleColor), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        actionBtn.setOnClickListener(v -> {
            boolean swapped = false;
            try {
                swapped = onToggle.run();
            } catch (Throwable ignored) {
                swapped = false;
            }
            if (!swapped) {
                dismissOnMain(true, true);
                return;
            }
            showingOriginalState = !showingOriginalState;
            applyActionLabel(actionBtn, uiCtx, showingOriginalState);
            performTick(v);
            scheduleAutoDismiss();
        });

        int topMargin = computeTopMargin(host, anchor, density);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = topMargin;

        pill.setAlpha(0f);
        pill.setTranslationY(-8f * density);
        host.addView(pill, lp);

        pill.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (activeChipRef != null && activeChipRef.get() == v) {
                    cancelTimer();
                    activeChipRef = null;
                    activeHostRef = null;
                    activeBusyId = null;
                }
            }
        });

        activeHostRef = new WeakReference<ViewGroup>(host);
        activeChipRef = new WeakReference<View>(pill);

        pill.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(SHOW_ANIM_MS)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        scheduleAutoDismiss();
    }

    private static void applyActionLabel(TextView view, Context ctx, boolean showingOriginal) {
        if (showingOriginal) {
            view.setText("\u21BB " + RamblerText.get(ctx, R.string.rambler_pd_undo_chip_ai));
        } else {
            view.setText("\u21BA " + RamblerText.get(ctx, R.string.rambler_pd_undo_chip_original));
        }
    }

    private static void scheduleAutoDismiss() {
        cancelTimer();
        dismissRunnable = () -> dismissOnMain(true, true);
        MAIN.postDelayed(dismissRunnable, AUTO_DISMISS_MS);
    }

    private static void cancelTimer() {
        if (dismissRunnable != null) {
            MAIN.removeCallbacks(dismissRunnable);
            dismissRunnable = null;
        }
    }

    private static void dismissOnMain(boolean animate, boolean notifyCallback) {
        cancelTimer();
        Runnable cb = notifyCallback ? onDismissCallback : null;
        onDismissCallback = null;

        ViewGroup host = activeHostRef != null ? activeHostRef.get() : null;
        View chip = activeChipRef != null ? activeChipRef.get() : null;
        activeHostRef = null;
        activeChipRef = null;
        activeBusyId = null;

        if (chip != null && host != null) {
            if (animate) {
                final ViewGroup h = host;
                final View c = chip;
                c.animate().cancel();
                c.animate()
                        .alpha(0f)
                        .translationY(-6f * c.getResources().getDisplayMetrics().density)
                        .setDuration(HIDE_ANIM_MS)
                        .withEndAction(() -> {
                            try {
                                h.removeView(c);
                            } catch (Throwable ignored) {
                                // Already detached.
                            }
                        })
                        .start();
            } else {
                chip.animate().cancel();
                try {
                    host.removeView(chip);
                } catch (Throwable ignored) {
                    // Already detached.
                }
            }
        }
        if (cb != null) {
            try {
                cb.run();
            } catch (Throwable ignored) {
                // Safe callback.
            }
        }
    }

    private static View pickAttachedView(WeakReference<View> ref) {
        if (ref == null) {
            return null;
        }
        View v = ref.get();
        if (v == null || !v.isAttachedToWindow()) {
            return null;
        }
        return v;
    }

    private static FrameLayout findOverlayFrame(View anchor) {
        if (anchor == null) {
            return null;
        }
        FrameLayout best = anchor instanceof FrameLayout ? (FrameLayout) anchor : null;
        View root = anchor.getRootView();
        if (root != null) {
            View content = root.findViewById(android.R.id.content);
            if (content instanceof FrameLayout && content.isAttachedToWindow()) {
                return (FrameLayout) content;
            }
            if (root instanceof FrameLayout && root.isAttachedToWindow()) {
                return (FrameLayout) root;
            }
        }
        View cur = anchor;
        while (cur.getParent() instanceof View) {
            cur = (View) cur.getParent();
            if (cur instanceof FrameLayout) {
                best = (FrameLayout) cur;
            }
        }
        return best;
    }

    private static int computeTopMargin(FrameLayout host, View anchor, float density) {
        int pad = Math.round(8f * density);
        try {
            if (anchor == host || anchor.getHeight() <= 0) {
                return pad;
            }
            int[] hostLoc = new int[2];
            int[] anchorLoc = new int[2];
            host.getLocationInWindow(hostLoc);
            anchor.getLocationInWindow(anchorLoc);
            int relativeTop = anchorLoc[1] - hostLoc[1];
            int maxTop = Math.max(0, host.getHeight() - Math.round(52f * density));
            return Math.max(pad, Math.min(relativeTop + pad, maxTop));
        } catch (Throwable ignored) {
            return pad;
        }
    }

    private static boolean isDarkKeyboard(View anchor) {
        try {
            int fg = RamblerWidgetThemeHelper.resolveControlColor(anchor);
            double r = Color.red(fg) / 255.0;
            double g = Color.green(fg) / 255.0;
            double b = Color.blue(fg) / 255.0;
            double lum = 0.2126 * r + 0.7152 * g + 0.0722 * b;
            // Light foreground icons indicate a dark keyboard theme.
            return lum >= 0.5;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static RippleDrawable pillRipple(int color, float radiusPx) {
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(radiusPx);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(color), null, mask);
    }

    private static RippleDrawable activePillBg(int fillColor, int rippleColor, float radiusPx) {
        GradientDrawable content = new GradientDrawable();
        content.setShape(GradientDrawable.RECTANGLE);
        content.setCornerRadius(radiusPx);
        content.setColor(fillColor);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.RECTANGLE);
        mask.setCornerRadius(radiusPx);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }
}
