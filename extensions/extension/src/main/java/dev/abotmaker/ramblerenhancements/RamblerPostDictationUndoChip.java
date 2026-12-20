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
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Compact floating ping-pong undo pill shown briefly after AI post-processing replaces a
 * dictation in place.
 *
 * <p>Tapping the pill reverts to the exact original Rambler text (and flips the chip to
 * re-apply the AI output), while tapping {@code ×} or waiting for the timeout dismisses it
 * cleanly. Floats over Gboard's keyboard window without mutating Gboard's layout hierarchy or
 * depending on Android Toast notifications (which may be suppressed if notifications are off).</p>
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

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile WeakReference<View> keyboardViewRef;
    private static volatile WeakReference<View> fallbackHostRef;
    private static WeakReference<ViewGroup> activeHostRef;
    private static WeakReference<View> activeChipRef;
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

    static void dismiss() {
        MAIN.post(() -> dismissOnMain(false, true));
    }

    static void clearForTesting() {
        cancelTimer();
        activeHostRef = null;
        activeChipRef = null;
        keyboardViewRef = null;
        fallbackHostRef = null;
        onDismissCallback = null;
        showingOriginalState = false;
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

        final int bgColor = darkTheme ? 0xEB1B1F27 : 0xF5FFFFFF;
        final int strokeColor = darkTheme ? 0x33FFFFFF : 0x1F000000;
        final int fgColor = darkTheme ? 0xFFF2F4F8 : 0xFF181B22;
        final int mutedFg = darkTheme ? 0xB3F2F4F8 : 0x99181B22;
        final int dividerColor = darkTheme ? 0x26FFFFFF : 0x18000000;
        final int rippleColor = darkTheme ? 0x26FFFFFF : 0x18000000;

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

        showingOriginalState = initialShowingOriginal;
        onDismissCallback = onDismiss;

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

        View divider = new View(uiCtx);
        divider.setBackgroundColor(dividerColor);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                Math.max(1, Math.round(1f * density)), Math.round(16f * density));
        pill.addView(divider, divLp);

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
        pill.addView(closeBtn, new LinearLayout.LayoutParams(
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
            try {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            } catch (Throwable ignored) {
                // Haptics are optional.
            }
            scheduleAutoDismiss();
        });

        closeBtn.setOnClickListener(v -> dismissOnMain(true, true));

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
}
