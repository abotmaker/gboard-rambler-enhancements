package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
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
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Compact inline Pause button positioned directly to the left of Gboard's right-side circular
 * tick button on the Rambler bar while listening.
 *
 * <p>Matches {@link RamblerCloseButton}'s neutral monochrome header tint and stroke weight. When
 * tapped (or triggered via Spacebar swipe right), stops listening cleanly while capturing the
 * segment transcript in the background, and covers Gboard's header slot with an opaque in-place
 * bar matching the native Rambler bar geometry ({@code ✕}, {@code Paused · MM:SS}, {@code ▶},
 * circular {@code (✓)}).</p>
 */
public final class RamblerPauseButton extends View implements ViewTreeObserver.OnPreDrawListener {
    private static final String BAR_TAG = "rambler_pause_resume_bar";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static WeakReference<ViewGroup> lastAnchorRootRef;
    private static WeakReference<View> lastLeftAnchorRef;
    private static WeakReference<View> lastAnchorViewRef;
    private static WeakReference<View> lastWaveformViewRef;
    private static BarGeometry lastGeometry;

    private static WeakReference<ViewGroup> activeBarHostRef;
    private static WeakReference<View> activeBarRef;
    private static TextView activeStatusView;
    private static View activeResumeView;

    private final FrameLayout root;
    private final View rightAnchor;
    private final View waveform;
    private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] rootLocation = new int[2];
    private final int[] anchorLocation = new int[2];
    private final int touchSize;
    private ViewTreeObserver observer;
    private boolean handlesTouch;

    private static final class BarGeometry {
        final WeakReference<FrameLayout> hostRef;
        final WeakReference<Context> uiContextRef;
        final int rootLeft;
        final int rootTop;
        final int rootWidth;
        final int rootHeight;
        final int cancelLeft;
        final int cancelTop;
        final int pauseLeft;
        final int rightBtnLeft;
        final int rightBtnTop;
        final int rightBtnWidth;
        final int rightBtnHeight;
        final int pillTop;
        final int pillHeight;
        final int neutralFg;
        final boolean dark;
        final int outerBg;
        final int pillBg;
        final float density;

        BarGeometry(
                FrameLayout host,
                Context uiContext,
                int rootLeft,
                int rootTop,
                int rootWidth,
                int rootHeight,
                int cancelLeft,
                int cancelTop,
                int pauseLeft,
                int rightBtnLeft,
                int rightBtnTop,
                int rightBtnWidth,
                int rightBtnHeight,
                int pillTop,
                int pillHeight,
                int neutralFg,
                boolean dark,
                int outerBg,
                int pillBg,
                float density) {
            this.hostRef = new WeakReference<FrameLayout>(host);
            this.uiContextRef = new WeakReference<Context>(uiContext);
            this.rootLeft = rootLeft;
            this.rootTop = rootTop;
            this.rootWidth = rootWidth;
            this.rootHeight = rootHeight;
            this.cancelLeft = cancelLeft;
            this.cancelTop = cancelTop;
            this.pauseLeft = pauseLeft;
            this.rightBtnLeft = rightBtnLeft;
            this.rightBtnTop = rightBtnTop;
            this.rightBtnWidth = rightBtnWidth;
            this.rightBtnHeight = rightBtnHeight;
            this.pillTop = pillTop;
            this.pillHeight = pillHeight;
            this.neutralFg = neutralFg;
            this.dark = dark;
            this.outerBg = outerBg;
            this.pillBg = pillBg;
            this.density = density;
        }
    }

    private RamblerPauseButton(
            FrameLayout root, View leftAnchor, View rightAnchor, View waveform) {
        super(root.getContext());
        this.root = root;
        this.rightAnchor = rightAnchor;
        this.waveform = waveform;
        float d = getResources().getDisplayMetrics().density;
        touchSize = Math.round(44 * d);
        icon.setColor(resolveMatchedIconColor(root, leftAnchor));
        icon.setStrokeWidth(2.0f * d);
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
            BarGeometry geom = captureGeometry(root, rightAnchor, waveform, this);
            lastAnchorRootRef = new WeakReference<ViewGroup>(root);
            lastAnchorViewRef = new WeakReference<View>(rightAnchor);
            lastWaveformViewRef = new WeakReference<View>(waveform);
            lastGeometry = geom;
            clear(root);
            if (RamblerPauseResumeRuntime.pauseFromLiveSession(clickCtx)) {
                showPausedBar(clickCtx, geom);
            }
        });
    }

    public static void update(ViewGroup root, View waveform, int rightAnchorId, Enum<?> state) {
        update(root, waveform, 0, rightAnchorId, state);
    }

    public static void update(
            ViewGroup root, View waveform, int leftAnchorId, int rightAnchorId, Enum<?> state) {
        if (!(root instanceof FrameLayout frame)) {
            return;
        }
        try {
            if (!RamblerDynamicConfig.FEATURE_PAUSE_RESUME
                    || !RamblerEnhancementsSettings.readPauseResumeEnabled(frame.getContext())
                    || rightAnchorId == 0) {
                clear(frame);
                return;
            }
            boolean waitingOrListening = isWaitingOrListening(state);
            View leftAnchor = (waitingOrListening && leftAnchorId != 0)
                    ? frame.findViewById(leftAnchorId) : null;
            View rightAnchor = waitingOrListening ? frame.findViewById(rightAnchorId) : null;
            if (waitingOrListening && rightAnchor != null) {
                lastAnchorRootRef = new WeakReference<ViewGroup>(frame);
                lastLeftAnchorRef = new WeakReference<View>(leftAnchor);
                lastAnchorViewRef = new WeakReference<View>(rightAnchor);
                lastWaveformViewRef = new WeakReference<View>(waveform);
            }
            if (!canPause(state)) {
                clear(frame);
                return;
            }
            RamblerPauseResumeRuntime.State rtState = RamblerPauseResumeRuntime.getState();
            if (rtState == RamblerPauseResumeRuntime.State.PAUSED) {
                // Resuming via Spacebar or mic tap preserves buffered segments.
                RamblerPauseResumeRuntime.prepareResumeForExternalTrigger();
            } else if (rtState == RamblerPauseResumeRuntime.State.RESUMED_LISTENING) {
                dismissPausedBar();
            }
            RamblerPauseButton existing = find(frame);
            if (existing != null && existing.rightAnchor == rightAnchor
                    && existing.waveform == waveform) {
                return;
            }
            clear(frame);
            if (rightAnchor != null) {
                RamblerPauseButton button = new RamblerPauseButton(frame, leftAnchor, rightAnchor, waveform);
                frame.addView(button, new FrameLayout.LayoutParams(
                        button.touchSize, button.touchSize, Gravity.TOP | Gravity.LEFT));
            }
        } catch (RuntimeException exception) {
            Log.w("RamblerPauseButton", "Unable to update pause dictation button", exception);
        }
    }

    static int resolveMatchedIconColor(FrameLayout root, View leftAnchor) {
        Integer closeColor = RamblerCloseButton.getRenderedIconColor(root);
        if (closeColor != null) {
            return closeColor.intValue();
        }
        if (leftAnchor != null) {
            return RamblerWidgetThemeHelper.resolveControlColor(leftAnchor);
        }
        return RamblerWidgetThemeHelper.resolveHeaderIconColor(root);
    }

    /** Triggered by Spacebar swipe-right gesture while actively listening. */
    static boolean triggerPauseFromGesture(Context context) {
        ViewGroup root = lastAnchorRootRef != null ? lastAnchorRootRef.get() : null;
        View rightAnchor = lastAnchorViewRef != null ? lastAnchorViewRef.get() : null;
        View waveform = lastWaveformViewRef != null ? lastWaveformViewRef.get() : null;
        RamblerPauseButton existing = find(root);
        BarGeometry geom = (root instanceof FrameLayout frame && frame.isAttachedToWindow())
                ? captureGeometry(frame, rightAnchor, waveform, existing)
                : lastGeometry;
        if (geom != null) {
            lastGeometry = geom;
        }
        if (root != null) {
            clear(root);
        }
        if (RamblerPauseResumeRuntime.pauseFromLiveSession(context)) {
            showPausedBar(context, geom);
            return true;
        }
        return false;
    }

    static void reshowPausedBar(long elapsedMs) {
        BarGeometry geom = lastGeometry;
        Context ctx = geom != null ? geom.uiContextRef.get() : null;
        if (ctx != null && geom != null) {
            showPausedBar(ctx, geom);
        }
    }

    private static boolean isWaitingOrListening(Enum<?> state) {
        return state != null && ("WAITING".equals(state.name()) || "LISTENING".equals(state.name()));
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

    private static RamblerCloseButton findCloseButton(ViewGroup root) {
        if (root != null) {
            for (int i = root.getChildCount() - 1; i >= 0; i--) {
                if (root.getChildAt(i) instanceof RamblerCloseButton button) {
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
        float halfH = 5.5f * d;
        float offset = 3.0f * d;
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

    // ---- Opaque In-Bar Paused UI matching Gboard's Rambler header ----

    private static BarGeometry captureGeometry(
            FrameLayout root, View rightAnchor, View waveform, RamblerPauseButton pauseBtn) {
        Context uiCtx = root.getContext();
        float d = Math.max(1f, uiCtx.getResources().getDisplayMetrics().density);
        int touchPx = Math.round(44f * d);
        FrameLayout host = findOverlayFrame(root);
        int[] hostLoc = new int[2];
        int[] rootLoc = new int[2];
        int[] anchorLoc = new int[2];
        if (host != null) {
            host.getLocationInWindow(hostLoc);
        }
        root.getLocationInWindow(rootLoc);
        int rootLeft = host != null ? Math.max(0, rootLoc[0] - hostLoc[0]) : 0;
        int rootTop = host != null ? Math.max(0, rootLoc[1] - hostLoc[1]) : 0;
        int rootWidth = root.getWidth() > 0 ? root.getWidth() : (host != null ? host.getWidth() : 0);
        int rootHeight = root.getHeight() > 0 ? root.getHeight() : Math.round(48f * d);

        int rightBtnWidth = Math.round(36f * d);
        int rightBtnHeight = Math.round(36f * d);
        int rightBtnLeft = Math.max(0, rootWidth - rightBtnWidth - Math.round(8f * d));
        int rightBtnTop = Math.max(0, (rootHeight - rightBtnHeight) / 2);
        if (rightAnchor != null && rightAnchor.getWidth() > 0 && rightAnchor.getHeight() > 0) {
            rightAnchor.getLocationInWindow(anchorLoc);
            int relL = anchorLoc[0] - rootLoc[0];
            int relT = anchorLoc[1] - rootLoc[1];
            int size = Math.min(rightAnchor.getWidth(), rightAnchor.getHeight());
            rightBtnWidth = Math.max(Math.round(32f * d), Math.min(size, Math.round(44f * d)));
            rightBtnHeight = rightBtnWidth;
            rightBtnLeft = Math.max(0, Math.min(rootWidth - rightBtnWidth,
                    relL + (rightAnchor.getWidth() - rightBtnWidth) / 2));
            rightBtnTop = Math.max(0, Math.min(rootHeight - rightBtnHeight,
                    relT + (rightAnchor.getHeight() - rightBtnHeight) / 2));
        }

        int pauseLeft = (pauseBtn != null && pauseBtn.getWidth() > 0 && pauseBtn.isShown())
                ? Math.round(pauseBtn.getX())
                : Math.max(0, rightBtnLeft - touchPx);

        RamblerCloseButton closeBtn = findCloseButton(root);
        int cancelLeft = (closeBtn != null && closeBtn.getWidth() > 0 && closeBtn.isShown())
                ? Math.round(closeBtn.getX())
                : Math.round(6f * d);
        int cancelTop = Math.max(0, (rootHeight - touchPx) / 2);

        int pillTop = Math.round(3f * d);
        int pillHeight = Math.max(Math.round(34f * d), rootHeight - Math.round(6f * d));
        if (waveform != null && waveform.getHeight() > 0) {
            int[] wfLoc = new int[2];
            waveform.getLocationInWindow(wfLoc);
            int relWfTop = wfLoc[1] - rootLoc[1];
            if (relWfTop >= 0 && relWfTop + waveform.getHeight() <= rootHeight + Math.round(4f * d)) {
                pillTop = Math.max(0, relWfTop);
                pillHeight = Math.min(rootHeight - pillTop, waveform.getHeight());
            }
        }

        View leftAnchor = lastLeftAnchorRef != null ? lastLeftAnchorRef.get() : null;
        int neutralFg = resolveMatchedIconColor(root, leftAnchor);
        boolean dark = relativeLuminance(neutralFg) >= 0.45;
        int outerBg = RamblerWidgetThemeHelper.resolveHeaderBackgroundColor(root, dark);
        int pillBg = RamblerWidgetThemeHelper.resolveHeaderPillColor(root, dark);

        return new BarGeometry(
                host, uiCtx, rootLeft, rootTop, rootWidth, rootHeight,
                cancelLeft, cancelTop, pauseLeft,
                rightBtnLeft, rightBtnTop, rightBtnWidth, rightBtnHeight,
                pillTop, pillHeight, neutralFg, dark, outerBg, pillBg, d);
    }

    private static void showPausedBar(Context context, BarGeometry geom) {
        MAIN.post(() -> showPausedBarOnMain(context, geom));
    }

    private static void showPausedBarOnMain(Context context, BarGeometry geom) {
        dismissPausedBarOnMain();

        FrameLayout host = (geom != null && geom.hostRef.get() != null
                && geom.hostRef.get().isAttachedToWindow())
                ? geom.hostRef.get()
                : null;
        if (host == null) {
            ViewGroup anchorRoot = lastAnchorRootRef != null ? lastAnchorRootRef.get() : null;
            if (anchorRoot != null && anchorRoot.isAttachedToWindow()) {
                host = findOverlayFrame(anchorRoot);
            }
        }
        if (host == null) {
            Log.w("RamblerPauseButton", "Unable to show paused bar: no attached overlay host");
            return;
        }

        View stale = host.findViewWithTag(BAR_TAG);
        if (stale != null) {
            host.removeView(stale);
        }

        final Context uiCtx = host.getContext() != null ? host.getContext() : context;
        final float d = geom != null ? geom.density : Math.max(1f, uiCtx.getResources().getDisplayMetrics().density);
        final int barW = (geom != null && geom.rootWidth > 0)
                ? geom.rootWidth
                : ViewGroup.LayoutParams.MATCH_PARENT;
        final int barH = (geom != null && geom.rootHeight > 0)
                ? geom.rootHeight
                : Math.round(48f * d);
        final int barLeft = geom != null ? geom.rootLeft : 0;
        final int barTop = geom != null ? geom.rootTop : 0;
        final int neutralFg = geom != null ? geom.neutralFg : 0xFFE3E3E3;
        final boolean dark = geom != null ? geom.dark : true;
        final int outerBg = geom != null ? geom.outerBg : (dark ? 0xFF000000 : 0xFFECEFF4);
        final int pillBg = geom != null ? geom.pillBg : (dark ? 0xFF14161A : 0xFFF6F8FB);
        final int strokeColor = dark ? 0x1EFFFFFF : 0x16000000;
        final int circleBg = dark ? 0xFF464A50 : 0xFFD7DCE4;
        final int ripple = (neutralFg & 0x00FFFFFF) | 0x26000000;
        final int touchPx = Math.round(44f * d);

        FrameLayout bar = new FrameLayout(uiCtx);
        bar.setTag(BAR_TAG);
        bar.setBackgroundColor(outerBg);
        bar.setClickable(true);
        bar.setFocusable(false);
        bar.setElevation(8f * d);

        // Full-width inner pill matching Gboard's Rambler header silhouette.
        int pillTop = geom != null ? geom.pillTop : Math.round(3f * d);
        int pillH = geom != null ? geom.pillHeight : Math.max(Math.round(34f * d), barH - Math.round(6f * d));
        View pillView = new View(uiCtx);
        GradientDrawable pillDrawable = new GradientDrawable();
        pillDrawable.setShape(GradientDrawable.RECTANGLE);
        pillDrawable.setCornerRadius(pillH * 0.5f);
        pillDrawable.setColor(pillBg);
        pillDrawable.setStroke(Math.max(1, Math.round(0.9f * d)), strokeColor);
        pillView.setBackground(pillDrawable);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, pillH, Gravity.TOP | Gravity.LEFT);
        pillLp.leftMargin = Math.round(2f * d);
        pillLp.rightMargin = Math.round(2f * d);
        pillLp.topMargin = pillTop;
        bar.addView(pillView, pillLp);

        // Left Cancel (✕) aligned with live RamblerCloseButton.
        int cancelLeft = geom != null ? geom.cancelLeft : Math.round(6f * d);
        int cancelTop = geom != null ? geom.cancelTop : Math.max(0, (barH - touchPx) / 2);
        View cancelBtn = new GlyphButtonView(uiCtx, GlyphButtonView.GLYPH_CANCEL, neutralFg, 0, ripple, d);
        cancelBtn.setContentDescription(RamblerText.get(uiCtx, R.string.rambler_close_cancel_dictation));
        cancelBtn.setOnClickListener(v -> {
            haptic(v);
            RamblerPauseResumeRuntime.cancelAndDiscard();
            dismissPausedBarOnMain();
        });
        FrameLayout.LayoutParams cancelLp = new FrameLayout.LayoutParams(touchPx, touchPx, Gravity.TOP | Gravity.LEFT);
        cancelLp.leftMargin = cancelLeft;
        cancelLp.topMargin = cancelTop;
        bar.addView(cancelBtn, cancelLp);

        // Far-right circular Done (✓) matching Gboard's circular tick button.
        int rightBtnW = geom != null ? geom.rightBtnWidth : Math.round(36f * d);
        int rightBtnH = geom != null ? geom.rightBtnHeight : Math.round(36f * d);
        int rightBtnLeft = geom != null ? geom.rightBtnLeft
                : Math.max(0, (barW > 0 ? barW : host.getWidth()) - rightBtnW - Math.round(8f * d));
        int rightBtnTop = geom != null ? geom.rightBtnTop : Math.max(0, (barH - rightBtnH) / 2);
        View doneBtn = new GlyphButtonView(uiCtx, GlyphButtonView.GLYPH_DONE, neutralFg, circleBg, ripple, d);
        doneBtn.setContentDescription(RamblerText.get(uiCtx, R.string.rambler_pause_done_cd));
        doneBtn.setOnClickListener(v -> {
            haptic(v);
            RamblerPauseResumeRuntime.finishAndCommit(uiCtx);
        });
        FrameLayout.LayoutParams doneLp = new FrameLayout.LayoutParams(rightBtnW, rightBtnH, Gravity.TOP | Gravity.LEFT);
        doneLp.leftMargin = rightBtnLeft;
        doneLp.topMargin = rightBtnTop;
        bar.addView(doneBtn, doneLp);

        // Resume (▶) aligned directly left of Done (exact same X as live ⏸).
        int pauseLeft = geom != null ? geom.pauseLeft : Math.max(0, rightBtnLeft - touchPx);
        View resumeBtn = new GlyphButtonView(uiCtx, GlyphButtonView.GLYPH_PLAY, neutralFg, 0, ripple, d);
        resumeBtn.setContentDescription(RamblerText.get(uiCtx, R.string.rambler_pause_resume_cd));
        resumeBtn.setOnClickListener(v -> {
            haptic(v);
            RamblerPauseResumeRuntime.resumeLiveSession(uiCtx);
        });
        FrameLayout.LayoutParams resumeLp = new FrameLayout.LayoutParams(touchPx, touchPx, Gravity.TOP | Gravity.LEFT);
        resumeLp.leftMargin = pauseLeft;
        resumeLp.topMargin = Math.max(0, (barH - touchPx) / 2);
        bar.addView(resumeBtn, resumeLp);

        // Centered status label between Cancel and Resume.
        TextView statusView = new TextView(uiCtx);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        statusView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        statusView.setTextColor((neutralFg & 0x00FFFFFF) | 0xE0000000);
        statusView.setSingleLine(true);
        statusView.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
        statusLp.leftMargin = Math.max(Math.round(52f * d), cancelLeft + touchPx);
        statusLp.rightMargin = Math.max(Math.round(92f * d),
                ((barW > 0 ? barW : host.getWidth()) - pauseLeft) + Math.round(4f * d));
        bar.addView(statusView, statusLp);

        activeBarHostRef = new WeakReference<ViewGroup>(host);
        activeBarRef = new WeakReference<View>(bar);
        activeStatusView = statusView;
        activeResumeView = resumeBtn;

        updateBarContent(uiCtx, RamblerPauseResumeRuntime.getState(),
                RamblerPauseResumeRuntime.currentElapsedSpeakingMs(), false);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                barW, barH, Gravity.TOP | Gravity.LEFT);
        barLp.leftMargin = barLeft;
        barLp.topMargin = host.getHeight() > 0
                ? Math.max(0, Math.min(barTop, Math.max(0, host.getHeight() - barH)))
                : Math.max(0, barTop);
        host.addView(bar, barLp);

        RamblerPauseResumeRuntime.setListener((s, elapsedMs, finishing) -> {
            if (s == RamblerPauseResumeRuntime.State.IDLE
                    || s == RamblerPauseResumeRuntime.State.RESUMED_LISTENING) {
                dismissPausedBarOnMain();
            } else {
                updateBarContent(uiCtx, s, elapsedMs, finishing);
            }
        });
    }

    private static void updateBarContent(
            Context ctx, RamblerPauseResumeRuntime.State s, long elapsedMs, boolean finishing) {
        TextView status = activeStatusView;
        View resume = activeResumeView;
        if (status == null || resume == null) {
            return;
        }
        String timer = RamblerPauseResumeRuntime.formatDuration(elapsedMs);
        if (finishing) {
            status.setText(RamblerText.get(ctx, R.string.rambler_pause_status_sending));
            resume.setEnabled(false);
            resume.setAlpha(0.45f);
        } else {
            status.setText(RamblerText.format(ctx, R.string.rambler_pause_status_paused, timer));
            resume.setEnabled(true);
            resume.setAlpha(1.0f);
        }
    }

    static void dismissPausedBar() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dismissPausedBarOnMain();
        } else {
            MAIN.post(RamblerPauseButton::dismissPausedBarOnMain);
        }
    }

    private static void dismissPausedBarOnMain() {
        RamblerPauseResumeRuntime.setListener(null);
        ViewGroup host = activeBarHostRef != null ? activeBarHostRef.get() : null;
        View bar = activeBarRef != null ? activeBarRef.get() : null;
        activeBarHostRef = null;
        activeBarRef = null;
        activeStatusView = null;
        activeResumeView = null;
        if (host != null && bar != null) {
            try {
                host.removeView(bar);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void haptic(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        } catch (Throwable ignored) {
        }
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

    private static double relativeLuminance(int color) {
        return 0.2126 * (Color.red(color) / 255.0)
                + 0.7152 * (Color.green(color) / 255.0)
                + 0.0722 * (Color.blue(color) / 255.0);
    }

    private static final class GlyphButtonView extends View {
        static final int GLYPH_CANCEL = 1;
        static final int GLYPH_PLAY = 2;
        static final int GLYPH_DONE = 3;

        private final int glyph;
        private final int circleBg;
        private final float d;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        GlyphButtonView(Context ctx, int glyph, int fgColor, int circleBg, int rippleColor, float d) {
            super(ctx);
            this.glyph = glyph;
            this.circleBg = circleBg;
            this.d = d;
            paint.setColor(fgColor);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);

            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), null, mask));
            setFocusable(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            if (circleBg != 0) {
                int savedColor = paint.getColor();
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(circleBg);
                canvas.drawCircle(cx, cy, Math.min(getWidth(), getHeight()) * 0.5f, paint);
                paint.setColor(savedColor);
            }
            if (glyph == GLYPH_CANCEL) {
                float arm = 5.0f * d;
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.0f * d);
                canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, paint);
                canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, paint);
            } else if (glyph == GLYPH_PLAY) {
                path.reset();
                float w = 4.8f * d;
                float h = 5.8f * d;
                path.moveTo(cx - w * 0.72f, cy - h);
                path.lineTo(cx + w * 1.05f, cy);
                path.lineTo(cx - w * 0.72f, cy + h);
                path.close();
                paint.setStyle(Paint.Style.FILL_AND_STROKE);
                paint.setStrokeWidth(1.0f * d);
                canvas.drawPath(path, paint);
            } else if (glyph == GLYPH_DONE) {
                path.reset();
                path.moveTo(cx - 5.6f * d, cy + 0.3f * d);
                path.lineTo(cx - 1.6f * d, cy + 4.2f * d);
                path.lineTo(cx + 5.8f * d, cy - 3.6f * d);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(2.2f * d);
                canvas.drawPath(path, paint);
            }
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return "android.widget.Button";
        }
    }
}
