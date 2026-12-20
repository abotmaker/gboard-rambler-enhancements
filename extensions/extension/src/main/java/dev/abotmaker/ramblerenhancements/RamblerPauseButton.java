package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Compact inline Pause button positioned immediately to the left of the right-side tick/done
 * button on Gboard's Rambler bar while listening.
 *
 * <p>When tapped, captures Segment 1 PCM via {@link RamblerPauseResumeRuntime}, aborts the live
 * stream so the mic turns off, and displays a sleek floating Paused/Recording bar over the
 * keyboard with {@code ✕} (discard), {@code ▶ / ⏸} (resume/pause local AudioRecord), elapsed
 * speaking timer, and {@code ✓} (encode OggOpus &amp; submit once).</p>
 */
public final class RamblerPauseButton extends View implements ViewTreeObserver.OnPreDrawListener {
    private static final String BAR_TAG = "rambler_pause_resume_bar";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WeakReference<View> lastAnchorRootRef;
    private static WeakReference<View> lastAnchorViewRef;
    private static WeakReference<ViewGroup> activeBarHostRef;
    private static WeakReference<View> activeBarRef;
    private static TextView activeStatusView;
    private static TextView activeToggleView;

    private final FrameLayout root;
    private final View rightAnchor;
    private final View waveform;
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] rootLocation = new int[2];
    private final int[] anchorLocation = new int[2];
    private final int touchSize;
    private ViewTreeObserver observer;
    private boolean handlesTouch;

    private RamblerPauseButton(FrameLayout root, View rightAnchor, View waveform) {
        super(root.getContext());
        this.root = root;
        this.rightAnchor = rightAnchor;
        this.waveform = waveform;
        touchSize = Math.round(44 * getResources().getDisplayMetrics().density);
        icon.setColor(RamblerWidgetThemeHelper.resolveControlColor(rightAnchor));
        icon.setStrokeWidth(2.2f * getResources().getDisplayMetrics().density);
        icon.setStrokeCap(Paint.Cap.ROUND);

        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        setBackground(new RippleDrawable(
                ColorStateList.valueOf((icon.getColor() & 0x00FFFFFF) | 0x26000000), null, mask));
        setContentDescription(RamblerText.get(getContext(), R.string.rambler_pause_btn_cd));
        setFocusable(true);
        setVisibility(INVISIBLE);
        setOnClickListener(view -> {
            try {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            } catch (Throwable ignored) {
            }
            Context clickCtx = getContext();
            FrameLayout overlayHost = findOverlayFrame(root);
            boolean dark = isDarkTheme(root);
            float d = clickCtx.getResources().getDisplayMetrics().density;
            int barTop = overlayHost != null
                    ? computeBarTop(overlayHost, root, d)
                    : Math.round(6f * d);
            lastAnchorRootRef = new WeakReference<View>(root);
            lastAnchorViewRef = new WeakReference<View>(rightAnchor);
            clear(root);
            if (RamblerPauseResumeRuntime.pauseFromLiveSession(clickCtx)) {
                showPausedBar(clickCtx, overlayHost, dark, barTop);
            }
        });
    }

    public static void update(ViewGroup root, View waveform, int rightAnchorId, Enum<?> state) {
        if (!(root instanceof FrameLayout frame)) {
            return;
        }
        try {
            if (!RamblerDynamicConfig.FEATURE_PAUSE_RESUME
                    || !RamblerEnhancementsSettings.readPauseResumeEnabled(frame.getContext())
                    || !canPause(state)
                    || rightAnchorId == 0) {
                clear(frame);
                return;
            }
            // If a paused/local session was already active and the user tapped mic again, discard it.
            if (RamblerPauseResumeRuntime.isSessionActive()) {
                dismissPausedBar();
                RamblerPauseResumeRuntime.cancelAndDiscard();
            }
            View rightAnchor = frame.findViewById(rightAnchorId);
            RamblerPauseButton existing = find(frame);
            if (existing != null && existing.rightAnchor == rightAnchor
                    && existing.waveform == waveform) {
                return;
            }
            clear(frame);
            if (rightAnchor != null) {
                lastAnchorRootRef = new WeakReference<View>(frame);
                lastAnchorViewRef = new WeakReference<View>(rightAnchor);
                RamblerPauseButton button = new RamblerPauseButton(frame, rightAnchor, waveform);
                frame.addView(button, new FrameLayout.LayoutParams(
                        button.touchSize, button.touchSize, Gravity.TOP | Gravity.LEFT));
            }
        } catch (RuntimeException exception) {
            Log.w("RamblerPauseButton", "Unable to update pause dictation button", exception);
        }
    }

    private static boolean canPause(Enum<?> state) {
        return state != null && "LISTENING".equals(state.name());
    }

    public static void clear(ViewGroup root) {
        RamblerPauseButton button = find(root);
        if (button != null) {
            root.removeView(button);
        }
    }

    private static RamblerPauseButton find(ViewGroup root) {
        if (root != null) {
            for (int i = root.getChildCount() - 1; i >= 0; i--) {
                if (root.getChildAt(i) instanceof RamblerPauseButton button) {
                    return button;
                }
            }
        }
        return null;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        observer = getViewTreeObserver();
        observer.addOnPreDrawListener(this);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (observer != null && observer.isAlive()) {
            observer.removeOnPreDrawListener(this);
        }
        observer = null;
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onPreDraw() {
        rightAnchor.getLocationInWindow(anchorLocation);
        root.getLocationInWindow(rootLocation);
        int left = anchorLocation[0] - rootLocation[0];
        int top = anchorLocation[1] - rootLocation[1];
        int right = left + rightAnchor.getWidth();
        // Always place directly to the left of the right-side tick button (or inward if mirrored).
        int x = left + right >= root.getWidth() ? left - touchSize : right;
        int y = Math.max(0, Math.min(root.getHeight() - touchSize,
                top + (rightAnchor.getHeight() - touchSize) / 2));
        if (!rightAnchor.isShown() || rightAnchor.getAlpha() <= 0.05f
                || rightAnchor.getWidth() == 0 || x < 0 || x + touchSize > root.getWidth()) {
            setVisibility(INVISIBLE);
            return true;
        }
        setX(x);
        setY(y);
        setAlpha(rightAnchor.getAlpha());
        setVisibility(VISIBLE);
        return true;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float d = getResources().getDisplayMetrics().density;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float halfH = 6.5f * d;
        float offset = 3.2f * d;
        canvas.drawLine(cx - offset, cy - halfH, cx - offset, cy + halfH, icon);
        canvas.drawLine(cx + offset, cy - halfH, cx + offset, cy + halfH, icon);
    }

    @Override
    public CharSequence getAccessibilityClassName() {
        return "android.widget.Button";
    }

    public static boolean dispatchTouchEvent(ViewGroup root, MotionEvent event) {
        RamblerPauseButton button = find(root);
        if (button == null) {
            return false;
        }
        float x = button.getX() - root.getScrollX();
        float y = button.getY() - root.getScrollY();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            button.handlesTouch = button.isShown()
                    && event.getX() >= x && event.getX() < x + button.getWidth()
                    && event.getY() >= y && event.getY() < y + button.getHeight();
        }
        if (!button.handlesTouch) {
            return false;
        }
        button.handlesTouch = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL;
        MotionEvent localEvent = MotionEvent.obtain(event);
        try {
            localEvent.offsetLocation(-x, -y);
            button.dispatchTouchEvent(localEvent);
        } finally {
            localEvent.recycle();
        }
        return true;
    }

    static void reserveWaveformSpace(View host, float density, float[] insets) {
        for (View view = host; view != null; view = view.getParent() instanceof View parent ? parent : null) {
            if (view instanceof FrameLayout frame) {
                RamblerPauseButton button = find(frame);
                if (button != null && button.waveform == host && button.isShown()) {
                    button.getLocationInWindow(button.rootLocation);
                    host.getLocationInWindow(button.anchorLocation);
                    int left = button.rootLocation[0] - button.anchorLocation[0];
                    int right = left + button.getWidth();
                    if (right <= 0 || left >= host.getWidth()) {
                        return;
                    }
                    if (left + right <= host.getWidth()) {
                        insets[0] = Math.max(insets[0], right / density);
                    } else {
                        insets[1] = Math.max(insets[1], (host.getWidth() - left) / density);
                    }
                    return;
                }
            }
        }
    }

    // ---- Floating Paused / Local Recording Bar ----

    private static void showPausedBar(
            Context context, FrameLayout preHost, boolean preDark, int preTopMargin) {
        MAIN.post(() -> showPausedBarOnMain(context, preHost, preDark, preTopMargin));
    }

    private static void showPausedBarOnMain(
            Context context, FrameLayout preHost, boolean preDark, int preTopMargin) {
        dismissPausedBarOnMain();

        View anchorRoot = lastAnchorRootRef != null ? lastAnchorRootRef.get() : null;
        FrameLayout host = (preHost != null && preHost.isAttachedToWindow())
                ? preHost
                : (anchorRoot != null && anchorRoot.isAttachedToWindow()
                        ? findOverlayFrame(anchorRoot)
                        : null);
        if (host == null) {
            Log.w("RamblerPauseButton", "Unable to show paused bar: no attached overlay host");
            return;
        }
        View stale = host.findViewWithTag(BAR_TAG);
        if (stale != null) {
            host.removeView(stale);
        }

        final Context uiCtx = host.getContext() != null ? host.getContext() : context;
        final float d = uiCtx.getResources().getDisplayMetrics().density;
        final boolean dark = preHost != null ? preDark : isDarkTheme(anchorRoot);

        final int bg = dark ? 0xF0181C24 : 0xF7FFFFFF;
        final int stroke = dark ? 0x33FFFFFF : 0x22000000;
        final int fg = dark ? 0xFFF2F4F8 : 0xFF181B22;
        final int muted = dark ? 0xB3F2F4F8 : 0x99181B22;
        final int ripple = dark ? 0x26FFFFFF : 0x1A000000;
        final int accent = dark ? 0xFF8AB4F8 : 0xFF1A73E8;

        LinearLayout bar = new LinearLayout(uiCtx);
        bar.setTag(BAR_TAG);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setElevation(14f * d);
        bar.setPadding(Math.round(8f * d), Math.round(4f * d), Math.round(8f * d), Math.round(4f * d));
        bar.setClickable(true);

        GradientDrawable bgDrawable = new GradientDrawable();
        bgDrawable.setShape(GradientDrawable.RECTANGLE);
        bgDrawable.setCornerRadius(999f * d);
        bgDrawable.setColor(bg);
        bgDrawable.setStroke(Math.max(1, Math.round(1f * d)), stroke);
        bar.setBackground(bgDrawable);

        // Cancel (×)
        TextView cancelBtn = iconButton(uiCtx, "\u2715", muted, ripple, d,
                RamblerText.get(uiCtx, R.string.rambler_close_cancel_dictation));
        cancelBtn.setOnClickListener(v -> {
            RamblerPauseResumeRuntime.cancelAndDiscard();
            dismissPausedBarOnMain();
        });
        bar.addView(cancelBtn, new LinearLayout.LayoutParams(
                Math.round(40f * d), Math.round(40f * d)));

        // Status + cumulative timer
        TextView statusView = new TextView(uiCtx);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        statusView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusView.setTextColor(fg);
        statusView.setSingleLine(true);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(Math.round(10f * d), 0, Math.round(10f * d), 0);
        bar.addView(statusView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Resume / Pause toggle (▶ / ⏸)
        TextView toggleBtn = iconButton(uiCtx, "\u25B6", accent, ripple, d,
                RamblerText.get(uiCtx, R.string.rambler_pause_resume_cd));
        toggleBtn.setOnClickListener(v -> {
            try {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            } catch (Throwable ignored) {
            }
            RamblerPauseResumeRuntime.State st = RamblerPauseResumeRuntime.getState();
            if (st == RamblerPauseResumeRuntime.State.PAUSED) {
                RamblerPauseResumeRuntime.resumeLocalRecording(uiCtx);
            } else if (st == RamblerPauseResumeRuntime.State.RECORDING_LOCAL) {
                RamblerPauseResumeRuntime.pauseLocalRecording(uiCtx);
            }
        });
        bar.addView(toggleBtn, new LinearLayout.LayoutParams(
                Math.round(40f * d), Math.round(40f * d)));

        // Finish & submit (✓)
        TextView doneBtn = iconButton(uiCtx, "\u2713", fg, ripple, d,
                RamblerText.get(uiCtx, R.string.rambler_pause_done_cd));
        doneBtn.setOnClickListener(v -> {
            try {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            } catch (Throwable ignored) {
            }
            RamblerPauseResumeRuntime.finishAndSubmit(uiCtx);
        });
        bar.addView(doneBtn, new LinearLayout.LayoutParams(
                Math.round(40f * d), Math.round(40f * d)));

        activeBarHostRef = new WeakReference<ViewGroup>(host);
        activeBarRef = new WeakReference<View>(bar);
        activeStatusView = statusView;
        activeToggleView = toggleBtn;

        updateBarContent(uiCtx, RamblerPauseResumeRuntime.getState(),
                RamblerPauseResumeRuntime.currentElapsedSpeakingMs());

        int pad = Math.round(6f * d);
        int topMargin = host.getHeight() > 0
                ? Math.max(pad, Math.min(preTopMargin, Math.max(pad, host.getHeight() - Math.round(56f * d))))
                : Math.max(pad, preTopMargin);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        lp.leftMargin = Math.round(12f * d);
        lp.rightMargin = Math.round(12f * d);
        lp.topMargin = topMargin;
        host.addView(bar, lp);

        RamblerPauseResumeRuntime.setListener((s, elapsedMs, err) -> {
            if (s == RamblerPauseResumeRuntime.State.IDLE) {
                dismissPausedBarOnMain();
            } else {
                updateBarContent(uiCtx, s, elapsedMs);
            }
        });
    }

    private static void updateBarContent(
            Context ctx, RamblerPauseResumeRuntime.State s, long elapsedMs) {
        TextView status = activeStatusView;
        TextView toggle = activeToggleView;
        if (status == null || toggle == null) {
            return;
        }
        String timer = RamblerPauseResumeRuntime.formatDuration(elapsedMs);
        if (s == RamblerPauseResumeRuntime.State.RECORDING_LOCAL) {
            status.setText("\u25CF " + RamblerText.format(ctx, R.string.rambler_pause_status_rec, timer));
            toggle.setText("\u275A\u275A");
            toggle.setContentDescription(RamblerText.get(ctx, R.string.rambler_pause_btn_cd));
        } else if (s == RamblerPauseResumeRuntime.State.SUBMITTING) {
            status.setText(RamblerText.get(ctx, R.string.rambler_pause_status_sending));
            toggle.setEnabled(false);
        } else {
            status.setText(RamblerText.format(ctx, R.string.rambler_pause_status_paused, timer));
            toggle.setText("\u25B6");
            toggle.setEnabled(true);
            toggle.setContentDescription(RamblerText.get(ctx, R.string.rambler_pause_resume_cd));
        }
    }

    private static void dismissPausedBar() {
        MAIN.post(RamblerPauseButton::dismissPausedBarOnMain);
    }

    private static void dismissPausedBarOnMain() {
        RamblerPauseResumeRuntime.setListener(null);
        ViewGroup host = activeBarHostRef != null ? activeBarHostRef.get() : null;
        View bar = activeBarRef != null ? activeBarRef.get() : null;
        activeBarHostRef = null;
        activeBarRef = null;
        activeStatusView = null;
        activeToggleView = null;
        if (host != null && bar != null) {
            try {
                host.removeView(bar);
            } catch (Throwable ignored) {
            }
        }
    }

    private static TextView iconButton(
            Context ctx, String glyph, int color, int rippleColor, float d, String cd) {
        TextView btn = new TextView(ctx);
        btn.setText(glyph);
        btn.setTextColor(color);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        btn.setGravity(Gravity.CENTER);
        btn.setContentDescription(cd);
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        btn.setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask));
        return btn;
    }

    private static FrameLayout findOverlayFrame(View anchor) {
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
        FrameLayout best = anchor instanceof FrameLayout ? (FrameLayout) anchor : null;
        View cur = anchor;
        while (cur.getParent() instanceof View) {
            cur = (View) cur.getParent();
            if (cur instanceof FrameLayout) {
                best = (FrameLayout) cur;
            }
        }
        return best;
    }

    private static int computeBarTop(FrameLayout host, View anchorRoot, float d) {
        int pad = Math.round(6f * d);
        try {
            int[] hostLoc = new int[2];
            int[] anchorLoc = new int[2];
            host.getLocationInWindow(hostLoc);
            anchorRoot.getLocationInWindow(anchorLoc);
            int rel = anchorLoc[1] - hostLoc[1];
            int maxTop = Math.max(0, host.getHeight() - Math.round(56f * d));
            return Math.max(pad, Math.min(rel + pad, maxTop));
        } catch (Throwable ignored) {
            return pad;
        }
    }

    private static boolean isDarkTheme(View anchor) {
        try {
            int fg = RamblerWidgetThemeHelper.resolveControlColor(anchor);
            double lum = 0.2126 * (Color.red(fg) / 255.0)
                    + 0.7152 * (Color.green(fg) / 255.0)
                    + 0.0722 * (Color.blue(fg) / 255.0);
            return lum >= 0.5;
        } catch (Throwable ignored) {
            return true;
        }
    }
}
