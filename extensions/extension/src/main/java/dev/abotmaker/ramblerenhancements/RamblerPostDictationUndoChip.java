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
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.List;

/**
 * Native-styled post-dictation action chip tray mounted over the center slot of Gboard's
 * keyboard toolbar header (leaving the left grid and right microphone icons visible and
 * clickable).
 *
 * <p>Colors are resolved dynamically from Gboard's active theme via
 * {@link RamblerWidgetThemeHelper#resolveToolbarChipColors(View)}, with plain text labels (no
 * ticks, arrows, or emojis) and an opaque center mask so underlying toolbar icons never bleed
 * through.</p>
 */
final class RamblerPostDictationUndoChip {
    static final long AUTO_DISMISS_MS = 7000L;
    private static final long SHOW_ANIM_MS = 140L;
    private static final long HIDE_ANIM_MS = 120L;
    private static final long THEME_REFRESH_DELAY_MS = 180L;
    private static final String CHIP_TAG = "rambler_post_ai_undo_chip";
    private static final String INNER_CAPSULE_TAG = "rambler_post_ai_undo_capsule";
    private static final String WIDGET_SOFT_KEYBOARD_VIEW_CLASS =
            "com.google.android.libraries.inputmethod.companionwidget.widget.WidgetSoftKeyboardView";

    private static final class StackedHost {
        final LinearLayout holder;
        final int insertIndex;

        StackedHost(LinearLayout holder, int insertIndex) {
            this.holder = holder;
            this.insertIndex = insertIndex;
        }
    }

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
    private static volatile WeakReference<View> headerViewRef;
    private static volatile WeakReference<View> bodyViewRef;
    private static volatile WeakReference<View> ramblerHeaderRef;
    private static volatile WeakReference<View> fallbackHostRef;
    private static WeakReference<ViewGroup> activeHostRef;
    private static WeakReference<View> activeChipRef;
    private static WeakReference<View> trackedHeaderRef;
    private static View.OnLayoutChangeListener trackedHeaderLayoutListener;
    private static View.OnAttachStateChangeListener trackedHeaderAttachListener;
    private static volatile String activeBusyId;
    private static int activeBarBg;
    private static int activeChipBg;
    private static Runnable dismissRunnable;
    private static Runnable themeRefreshRunnable;
    private static Runnable onDismissCallback;
    private static boolean showingOriginalState;

    private RamblerPostDictationUndoChip() {
    }

    private static boolean isWidgetRoot(View view) {
        return view != null && WIDGET_SOFT_KEYBOARD_VIEW_CLASS.equals(view.getClass().getName());
    }

    static void rememberKeyboardView(View view) {
        if (view == null || isWidgetRoot(view)) {
            return;
        }
        float density = safeDensity(view.getContext());
        int maxHeaderH = Math.round(96f * density);
        int h = view.getHeight();
        if (h > 0 && h <= maxHeaderH) {
            headerViewRef = new WeakReference<View>(view);
        } else if (h > maxHeaderH) {
            bodyViewRef = new WeakReference<View>(view);
        } else if (fallbackHostRef == null || fallbackHostRef.get() == null) {
            fallbackHostRef = new WeakReference<View>(view);
        }
    }

    static void rememberFallbackHost(View view) {
        if (view == null) {
            return;
        }
        if (!isWidgetRoot(view)) {
            ramblerHeaderRef = new WeakReference<View>(view);
        }
        fallbackHostRef = new WeakReference<View>(view);
    }

    static void show(
            final Context context,
            final boolean initialShowingOriginal,
            final ToggleAction onToggle,
            final Runnable onDismiss) {
        if (context == null || onToggle == null) {
            return;
        }
        MAIN.post(() -> showLegacyOnMain(context, initialShowingOriginal, onToggle, onDismiss));
    }

    private static void showLegacyOnMain(
            Context context,
            boolean initialShowingOriginal,
            ToggleAction onToggle,
            Runnable onDismiss) {
        showingOriginalState = initialShowingOriginal;
        String autoLabel = initialShowingOriginal
                ? RamblerText.get(context, R.string.rambler_pd_undo_chip_ai)
                : null;
        ActionCallback callback = chipId -> {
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
            showLegacyOnMain(context, showingOriginalState, onToggle, onDismiss);
        };
        showActionBarOnMain(
                context,
                Collections.<ChipItem>emptyList(),
                null,
                null,
                !initialShowingOriginal,
                autoLabel,
                callback,
                onDismiss);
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
        cancelThemeRefresh();
        clearTrackedHeaderListeners();
        activeHostRef = null;
        activeChipRef = null;
        activeBusyId = null;
        activeBarBg = 0;
        activeChipBg = 0;
        headerViewRef = null;
        bodyViewRef = null;
        ramblerHeaderRef = null;
        fallbackHostRef = null;
        onDismissCallback = null;
        showingOriginalState = false;
    }

    static View resolveToolbarHeaderView() {
        View header = pickView(headerViewRef);
        if (header != null && isValidToolbarHeader(header)) {
            return header;
        }

        View body = pickAttachedView(bodyViewRef);
        View scanRoot = findAnyAttachedRoot(bodyViewRef, ramblerHeaderRef, headerViewRef, fallbackHostRef);
        if (scanRoot != null) {
            View found = findVisibleToolbarHeader(scanRoot, body);
            if (found != null) {
                headerViewRef = new WeakReference<View>(found);
                return found;
            }
        }

        View ramblerHeader = pickAttachedView(ramblerHeaderRef);
        if (ramblerHeader != null) {
            if (isValidToolbarHeader(ramblerHeader)) {
                return ramblerHeader;
            }
            if (ramblerHeader.getParent() instanceof ViewGroup parent
                    && isValidToolbarHeader(parent)) {
                return parent;
            }
        }

        // Synthetic/test fallback only — never return bodyViewRef so chips never cover QWERTY keys.
        View fallback = pickAttachedView(fallbackHostRef);
        if (fallback != null && !isWidgetRoot(fallback) && fallback != body) {
            return fallback;
        }
        return null;
    }

    private static boolean isValidToolbarHeader(View view) {
        if (view == null || !view.isAttachedToWindow() || !view.isShown() || isWidgetRoot(view)) {
            return false;
        }
        float density = safeDensity(view.getContext());
        int minH = Math.round(28f * density);
        int maxH = Math.round(96f * density);
        int h = view.getHeight();
        return view.getWidth() > 0 && h >= minH && h <= maxH;
    }

    private static View findAnyAttachedRoot(
            WeakReference<View> r1,
            WeakReference<View> r2,
            WeakReference<View> r3,
            WeakReference<View> r4) {
        View[] candidates = new View[] {
                pickAttachedView(r1),
                pickAttachedView(r2),
                pickAttachedView(r3),
                pickAttachedView(r4)
        };
        for (View v : candidates) {
            if (v != null && v.getRootView() != null) {
                return v.getRootView();
            }
        }
        return null;
    }

    private static View findVisibleToolbarHeader(View root, View body) {
        float density = safeDensity(root.getContext());
        int minH = Math.round(28f * density);
        int maxH = Math.round(96f * density);
        int[] bodyLoc = new int[2];
        boolean hasBody = body != null && body.isAttachedToWindow()
                && body.getWidth() > 0 && body.getHeight() > maxH;
        if (hasBody) {
            body.getLocationInWindow(bodyLoc);
        }

        HeaderSearchResult result = new HeaderSearchResult();
        scanForToolbarHeader(root, body, hasBody, bodyLoc[1], minH, maxH, density, 0, result);
        if (result.softKeyboardHeader != null) {
            return result.softKeyboardHeader;
        }
        return result.aboveBodyHeader;
    }

    private static final class HeaderSearchResult {
        View softKeyboardHeader;
        int bestSoftDist = Integer.MAX_VALUE;
        View aboveBodyHeader;
        int bestAboveDist = Integer.MAX_VALUE;
    }

    private static void scanForToolbarHeader(
            View view,
            View body,
            boolean hasBody,
            int bodyTop,
            int minH,
            int maxH,
            float density,
            int depth,
            HeaderSearchResult result) {
        if (view == null || depth > 16 || !(view instanceof ViewGroup group)
                || view == body || CHIP_TAG.equals(view.getTag())) {
            return;
        }
        if (!view.isAttachedToWindow() || !view.isShown() || view.getWidth() <= 0) {
            return;
        }
        int h = view.getHeight();
        if (!isWidgetRoot(view) && h >= minH && h <= maxH) {
            String clsName = view.getClass().getName();
            int[] loc = new int[2];
            view.getLocationInWindow(loc);
            int dist = hasBody ? Math.abs(bodyTop - (loc[1] + h)) : 0;
            if (clsName.endsWith(".SoftKeyboardView")) {
                if (dist < result.bestSoftDist || result.softKeyboardHeader == null) {
                    result.softKeyboardHeader = view;
                    result.bestSoftDist = dist;
                }
            } else if (hasBody
                    && view.getWidth() >= body.getWidth() * 0.75f
                    && loc[1] + h <= bodyTop + Math.round(16f * density)
                    && loc[1] >= bodyTop - Math.round(110f * density)) {
                int gap = Math.abs(bodyTop - (loc[1] + h));
                if (gap < result.bestAboveDist || result.aboveBodyHeader == null) {
                    result.aboveBodyHeader = view;
                    result.bestAboveDist = gap;
                }
            }
        }
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            scanForToolbarHeader(
                    group.getChildAt(i), body, hasBody, bodyTop, minH, maxH, density, depth + 1, result);
        }
    }

    private static StackedHost findKeyboardHolderHost(View toolbarHeader) {
        if (toolbarHeader == null) {
            return null;
        }
        StackedHost fallback = null;
        View directChild = toolbarHeader;
        ViewParent parent = toolbarHeader.getParent();
        int depth = 0;
        while (parent instanceof View p && depth < 6) {
            if (p instanceof LinearLayout ll
                    && ll.getOrientation() == LinearLayout.VERTICAL
                    && ll.getId() != android.R.id.content) {
                int idx = Math.max(0, ll.indexOfChild(directChild));
                if (ll.getClass().getName().endsWith(".KeyboardHolder")) {
                    return new StackedHost(ll, idx);
                }
                if (fallback == null && ll.getChildCount() >= 2) {
                    fallback = new StackedHost(ll, idx);
                }
            }
            directChild = p;
            parent = p.getParent();
            depth++;
        }
        return fallback;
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
        cancelThemeRefresh();
        View toolbarHeader = resolveToolbarHeaderView();
        if (toolbarHeader == null) {
            return;
        }

        final Context uiCtx = toolbarHeader.getContext() != null ? toolbarHeader.getContext() : context;
        final float density = safeDensity(uiCtx);
        final RamblerWidgetThemeHelper.ToolbarChipPalette pal =
                RamblerWidgetThemeHelper.resolveToolbarChipColors(toolbarHeader);

        StackedHost stacked = findKeyboardHolderHost(toolbarHeader);
        if (stacked != null) {
            showStackedAboveToolbar(
                    uiCtx, density, pal, toolbarHeader, stacked,
                    chips, activeId, busyId, showOriginal, autoResumeLabel, callback, onDismiss);
            return;
        }

        FrameLayout host = findOverlayFrame(toolbarHeader);
        if (host == null) {
            return;
        }

        FrameLayout.LayoutParams trayLp = computeTrayLayoutParams(host, toolbarHeader, density);

        LinearLayout tray = null;
        View existingChip = activeChipRef != null ? activeChipRef.get() : null;
        ViewGroup existingHost = activeHostRef != null ? activeHostRef.get() : null;
        boolean reusing = false;
        if (existingChip instanceof LinearLayout && existingHost == host && existingChip.isAttachedToWindow()) {
            tray = (LinearLayout) existingChip;
            tray.animate().cancel();
            tray.setAlpha(1f);
            tray.setLayoutParams(trayLp);
            reusing = true;
        } else {
            dismissOnMain(false, false);
            View stale = host.findViewWithTag(CHIP_TAG);
            if (stale != null) {
                host.removeView(stale);
            }
            tray = createTrayContainer(uiCtx, pal.barBg, trayLp.height);
        }

        activeBarBg = pal.barBg;
        activeChipBg = pal.chipBg;
        applyTrayBackground(tray, pal.barBg, trayLp.height);
        populateTray(
                tray, uiCtx, density, pal,
                chips, activeId, busyId, showOriginal, autoResumeLabel, callback, onDismiss, false);

        if (!reusing) {
            tray.setAlpha(0f);
            host.addView(tray, trayLp);
            attachDetachCleanupListener(tray);
            activeHostRef = new WeakReference<ViewGroup>(host);
            activeChipRef = new WeakReference<View>(tray);

            tray.animate()
                    .alpha(1f)
                    .setDuration(SHOW_ANIM_MS)
                    .start();
        }

        trackToolbarHeader(toolbarHeader, host, tray, density, false);

        if (busyId != null) {
            cancelTimer();
        } else {
            scheduleAutoDismiss();
            scheduleThemeRefresh(
                    tray, tray, trayLp.height, toolbarHeader, uiCtx, density,
                    chips, activeId, showOriginal, autoResumeLabel, callback, onDismiss, false);
        }
    }

    private static int computeStackedSideInsetPx(View toolbarHeader, float density) {
        if (toolbarHeader == null) {
            return 0;
        }
        int pad = Math.min(toolbarHeader.getPaddingLeft(), toolbarHeader.getPaddingRight());
        int margin = 0;
        if (toolbarHeader.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
            margin = Math.min(Math.max(0, mlp.leftMargin), Math.max(0, mlp.rightMargin));
        }
        return Math.max(0, Math.min(Math.round(8f * density), Math.max(pad, margin)));
    }

    private static int computeStackedCapsuleHeightPx(View toolbarHeader, float density) {
        int h = toolbarHeader != null ? toolbarHeader.getHeight() : 0;
        int minH = Math.round(42f * density);
        int maxH = Math.round(48f * density);
        if (h >= Math.round(40f * density) && h <= Math.round(54f * density)) {
            return Math.max(minH, Math.min(maxH, h - Math.round(2f * density)));
        }
        return Math.round(44f * density);
    }

    private static void showStackedAboveToolbar(
            Context uiCtx,
            float density,
            RamblerWidgetThemeHelper.ToolbarChipPalette pal,
            View toolbarHeader,
            StackedHost stacked,
            List<ChipItem> chips,
            String activeId,
            String busyId,
            boolean showOriginal,
            String autoResumeLabel,
            ActionCallback callback,
            Runnable onDismiss) {
        final int sideInset = computeStackedSideInsetPx(toolbarHeader, density);
        final int capsuleH = computeStackedCapsuleHeightPx(toolbarHeader, density);
        LinearLayout wrapper = null;
        LinearLayout capsule = null;
        View existingChip = activeChipRef != null ? activeChipRef.get() : null;
        ViewGroup existingHost = activeHostRef != null ? activeHostRef.get() : null;
        boolean reusing = false;
        if (existingChip instanceof LinearLayout
                && existingHost == stacked.holder
                && existingChip.isAttachedToWindow()) {
            View inner = existingChip.findViewWithTag(INNER_CAPSULE_TAG);
            if (inner instanceof LinearLayout innerLl) {
                wrapper = (LinearLayout) existingChip;
                capsule = innerLl;
                wrapper.animate().cancel();
                wrapper.setAlpha(1f);
                wrapper.setPadding(
                        sideInset,
                        Math.round(4f * density),
                        sideInset,
                        Math.round(2f * density));
                ViewGroup.LayoutParams capLp = capsule.getLayoutParams();
                if (capLp != null && capLp.height != capsuleH) {
                    capLp.height = capsuleH;
                    capsule.setLayoutParams(capLp);
                }
                reusing = true;
            }
        }
        if (!reusing) {
            dismissOnMain(false, false);
            View stale = stacked.holder.findViewWithTag(CHIP_TAG);
            if (stale != null) {
                stacked.holder.removeView(stale);
            }
            wrapper = new LinearLayout(uiCtx);
            wrapper.setTag(CHIP_TAG);
            wrapper.setOrientation(LinearLayout.HORIZONTAL);
            wrapper.setGravity(Gravity.CENTER_VERTICAL);
            wrapper.setPadding(
                    sideInset,
                    Math.round(4f * density),
                    sideInset,
                    Math.round(2f * density));
            wrapper.setClickable(true);
            wrapper.setFocusable(false);

            capsule = new LinearLayout(uiCtx);
            capsule.setTag(INNER_CAPSULE_TAG);
            capsule.setOrientation(LinearLayout.HORIZONTAL);
            capsule.setGravity(Gravity.CENTER_VERTICAL);
            capsule.setPadding(Math.round(6f * density), 0, Math.round(6f * density), 0);
            capsule.setElevation(0f);
            wrapper.addView(capsule, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, capsuleH));
        }

        activeBarBg = pal.stackedBarBg;
        activeChipBg = pal.stackedChipBg;
        applyTrayBackground(capsule, pal.stackedBarBg, capsuleH);
        populateTray(
                capsule, uiCtx, density, pal,
                chips, activeId, busyId, showOriginal, autoResumeLabel, callback, onDismiss, true);

        if (!reusing) {
            wrapper.setAlpha(0f);
            int idx = Math.max(0, Math.min(stacked.insertIndex, stacked.holder.getChildCount()));
            stacked.holder.addView(wrapper, idx, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            attachDetachCleanupListener(wrapper);
            activeHostRef = new WeakReference<ViewGroup>(stacked.holder);
            activeChipRef = new WeakReference<View>(wrapper);

            wrapper.animate()
                    .alpha(1f)
                    .setDuration(SHOW_ANIM_MS)
                    .start();
        }

        trackToolbarHeader(toolbarHeader, stacked.holder, wrapper, density, true);

        if (busyId != null) {
            cancelTimer();
        } else {
            scheduleAutoDismiss();
            scheduleThemeRefresh(
                    wrapper, capsule, capsuleH, toolbarHeader, uiCtx, density,
                    chips, activeId, showOriginal, autoResumeLabel, callback, onDismiss, true);
        }
    }

    private static void attachDetachCleanupListener(View rootTray) {
        rootTray.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (activeChipRef != null && activeChipRef.get() == v) {
                    cancelTimer();
                    cancelThemeRefresh();
                    clearTrackedHeaderListeners();
                    activeChipRef = null;
                    activeHostRef = null;
                    activeBusyId = null;
                }
            }
        });
    }

    private static void trackToolbarHeader(
            View toolbarHeader, ViewGroup host, LinearLayout tray, float density, boolean isStacked) {
        clearTrackedHeaderListeners();
        View.OnLayoutChangeListener layoutListener = new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(
                    View v, int left, int top, int right, int bottom,
                    int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (trackedHeaderLayoutListener != this) {
                    v.removeOnLayoutChangeListener(this);
                    return;
                }
                if (activeChipRef == null || activeChipRef.get() != tray) {
                    clearTrackedHeaderListeners();
                    return;
                }
                if (!v.isAttachedToWindow() || !v.isShown() || v.getWidth() <= 0) {
                    dismissOnMain(false, true);
                    return;
                }
                if (isStacked || !(host instanceof FrameLayout frameHost)) {
                    return;
                }
                FrameLayout.LayoutParams updated = computeTrayLayoutParams(frameHost, v, density);
                ViewGroup.LayoutParams cur = tray.getLayoutParams();
                if (!(cur instanceof FrameLayout.LayoutParams curLp)
                        || curLp.leftMargin != updated.leftMargin
                        || curLp.topMargin != updated.topMargin
                        || curLp.width != updated.width
                        || curLp.height != updated.height) {
                    tray.setLayoutParams(updated);
                    int barBg = RamblerWidgetThemeHelper.resolveToolbarChipColors(v).barBg;
                    applyTrayBackground(tray, barBg, updated.height);
                }
            }
        };
        View.OnAttachStateChangeListener attachListener = new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (trackedHeaderAttachListener == this) {
                    dismissOnMain(false, true);
                }
            }
        };
        trackedHeaderRef = new WeakReference<View>(toolbarHeader);
        trackedHeaderLayoutListener = layoutListener;
        trackedHeaderAttachListener = attachListener;
        toolbarHeader.addOnLayoutChangeListener(layoutListener);
        toolbarHeader.addOnAttachStateChangeListener(attachListener);
    }

    private static void clearTrackedHeaderListeners() {
        View header = trackedHeaderRef != null ? trackedHeaderRef.get() : null;
        View.OnLayoutChangeListener layoutListener = trackedHeaderLayoutListener;
        View.OnAttachStateChangeListener attachListener = trackedHeaderAttachListener;
        trackedHeaderRef = null;
        trackedHeaderLayoutListener = null;
        trackedHeaderAttachListener = null;
        if (header != null) {
            if (layoutListener != null) {
                header.removeOnLayoutChangeListener(layoutListener);
            }
            if (attachListener != null) {
                header.removeOnAttachStateChangeListener(attachListener);
            }
        }
    }

    private static FrameLayout.LayoutParams computeTrayLayoutParams(
            FrameLayout host, View header, float density) {
        int[] hostLoc = new int[2];
        int[] headerLoc = new int[2];
        host.getLocationInWindow(hostLoc);
        header.getLocationInWindow(headerLoc);
        int relLeft = headerLoc[0] - hostLoc[0];
        int relTop = headerLoc[1] - hostLoc[1];
        int headerW = header.getWidth();
        int headerH = header.getHeight();

        int[] insets = new int[2];
        computeToolbarSideInsets(header, density, insets);
        int trayW = Math.max(0, headerW - insets[0] - insets[1]);
        int trayH = Math.min(
                headerH,
                Math.max(Math.round(36f * density),
                        Math.min(Math.round(44f * density), headerH - Math.round(4f * density))));
        if (trayH <= 0) {
            trayH = Math.max(Math.round(36f * density), headerH);
        }
        int trayLeft = relLeft + insets[0];
        int trayTop = relTop + Math.max(0, (headerH - trayH) / 2);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                trayW, trayH, Gravity.TOP | Gravity.LEFT);
        lp.leftMargin = trayLeft;
        lp.topMargin = trayTop;
        return lp;
    }

    static void computeToolbarSideInsets(View header, float density, int[] out) {
        int headerW = header.getWidth();
        int left = Math.round(52f * density);
        int right = Math.round(56f * density);

        int[] headerLoc = new int[2];
        header.getLocationInWindow(headerLoc);
        int minEdgeW = Math.round(32f * density);
        int maxEdgeW = Math.round(68f * density);
        int minEdgeH = Math.round(28f * density);
        int edgeSlop = Math.round(18f * density);
        int minLeftBound = Math.round(42f * density);
        int maxLeftBound = Math.round(70f * density);
        int minRightBound = Math.round(44f * density);
        int maxRightBound = Math.round(72f * density);

        if (header instanceof ViewGroup group) {
            int[] found = new int[] {left, right};
            inspectEdgeButtons(
                    group, headerLoc[0], headerW,
                    minEdgeW, maxEdgeW, minEdgeH, edgeSlop,
                    minLeftBound, maxLeftBound, minRightBound, maxRightBound,
                    0, found);
            left = Math.max(Math.round(46f * density), Math.min(Math.round(68f * density), found[0]));
            right = Math.max(Math.round(50f * density), Math.min(Math.round(72f * density), found[1]));
        }

        if (headerW - left - right < Math.round(140f * density)) {
            left = Math.round(6f * density);
            right = Math.round(6f * density);
        }
        out[0] = left;
        out[1] = right;
    }

    private static void inspectEdgeButtons(
            ViewGroup group,
            int headerWinLeft,
            int headerW,
            int minEdgeW,
            int maxEdgeW,
            int minEdgeH,
            int edgeSlop,
            int minLeftBound,
            int maxLeftBound,
            int minRightBound,
            int maxRightBound,
            int depth,
            int[] out) {
        if (depth > 5) {
            return;
        }
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child == null || !child.isShown() || CHIP_TAG.equals(child.getTag())) {
                continue;
            }
            int cw = child.getWidth();
            int ch = child.getHeight();
            if (cw >= minEdgeW && cw <= maxEdgeW && ch >= minEdgeH) {
                int[] loc = new int[2];
                child.getLocationInWindow(loc);
                int relL = loc[0] - headerWinLeft;
                int relR = relL + cw;
                if (relL <= edgeSlop && relR >= minLeftBound && relR <= maxLeftBound) {
                    out[0] = Math.max(out[0], relR);
                }
                int distFromRight = headerW - relL;
                if (relR >= headerW - edgeSlop
                        && distFromRight >= minRightBound && distFromRight <= maxRightBound) {
                    out[1] = Math.max(out[1], distFromRight);
                }
            }
            if (child instanceof ViewGroup nested) {
                inspectEdgeButtons(
                        nested, headerWinLeft, headerW,
                        minEdgeW, maxEdgeW, minEdgeH, edgeSlop,
                        minLeftBound, maxLeftBound, minRightBound, maxRightBound,
                        depth + 1, out);
            }
        }
    }

    private static LinearLayout createTrayContainer(Context uiCtx, int barBg, int heightPx) {
        LinearLayout tray = new LinearLayout(uiCtx);
        tray.setTag(CHIP_TAG);
        tray.setOrientation(LinearLayout.HORIZONTAL);
        tray.setGravity(Gravity.CENTER_VERTICAL);
        tray.setElevation(0f);
        tray.setClickable(true);
        tray.setFocusable(false);
        applyTrayBackground(tray, barBg, heightPx);
        return tray;
    }

    private static void applyTrayBackground(LinearLayout tray, int barBg, int heightPx) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(Math.max(1f, heightPx * 0.5f));
        bg.setColor(barBg);
        tray.setBackground(bg);
    }

    private static void populateTray(
            LinearLayout tray,
            Context uiCtx,
            float density,
            RamblerWidgetThemeHelper.ToolbarChipPalette pal,
            List<ChipItem> chips,
            String activeId,
            String busyId,
            boolean showOriginal,
            String autoResumeLabel,
            ActionCallback callback,
            Runnable onDismiss,
            boolean isStacked) {
        final boolean anyBusy = busyId != null;
        final int idleChipBg = isStacked ? pal.stackedChipBg : pal.chipBg;
        final int chipH = Math.round(34f * density);
        final int gapPx = Math.round(6f * density);

        tray.removeAllViews();
        activeBusyId = busyId;
        onDismissCallback = onDismiss;

        // Pinned circular close (×) button on the left matching Gboard's native toolbar button.
        CloseGlyphView closeBtn = new CloseGlyphView(uiCtx, idleChipBg, pal.chipFg, pal.rippleColor, density);
        closeBtn.setContentDescription(RamblerText.get(uiCtx, R.string.rambler_pd_undo_chip_dismiss));
        closeBtn.setOnClickListener(v -> dismissOnMain(true, true));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(chipH, chipH);
        closeLp.rightMargin = gapPx;
        tray.addView(closeBtn, closeLp);

        BalanceScrollView scroll = new BalanceScrollView(uiCtx, isStacked ? (chipH + gapPx) : 0);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(true);

        LinearLayout itemsRow = new LinearLayout(uiCtx);
        itemsRow.setOrientation(LinearLayout.HORIZONTAL);
        itemsRow.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
        scroll.addView(itemsRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (showOriginal) {
            TextView origBtn = createChipButton(
                    uiCtx, density,
                    RamblerText.get(uiCtx, R.string.rambler_pd_undo_chip_original),
                    idleChipBg, pal.chipFg, pal.rippleColor);
            origBtn.setAlpha(anyBusy ? 0.45f : 1f);
            origBtn.setEnabled(!anyBusy);
            origBtn.setOnClickListener(v -> {
                performTick(v);
                callback.onSelectChip(null);
            });
            itemsRow.addView(origBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
        }

        if (autoResumeLabel != null && !autoResumeLabel.isEmpty()) {
            TextView resumeBtn = createChipButton(
                    uiCtx, density, autoResumeLabel,
                    idleChipBg, pal.chipFg, pal.rippleColor);
            resumeBtn.setAlpha(anyBusy ? 0.45f : 1f);
            resumeBtn.setEnabled(!anyBusy);
            resumeBtn.setOnClickListener(v -> {
                performTick(v);
                callback.onSelectChip(RamblerPostDictationByok.AUTO_CHIP_ID);
            });
            itemsRow.addView(resumeBtn, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
        }

        if (chips != null) {
            for (ChipItem chip : chips) {
                if (chip == null || chip.label.isEmpty()) {
                    continue;
                }
                boolean isBusy = chip.id != null && chip.id.equals(busyId);
                boolean isActive = !isBusy && chip.id != null && chip.id.equals(activeId);
                if (isBusy) {
                    LinearLayout busyPill = new LinearLayout(uiCtx);
                    busyPill.setOrientation(LinearLayout.HORIZONTAL);
                    busyPill.setGravity(Gravity.CENTER_VERTICAL);
                    busyPill.setPadding(
                            Math.round(12f * density), 0, Math.round(13f * density), 0);
                    busyPill.setBackground(chipPillBg(idleChipBg, pal.rippleColor, 999f * density));

                    ProgressBar spinner = new ProgressBar(uiCtx, null, android.R.attr.progressBarStyleSmall);
                    spinner.setIndeterminate(true);
                    spinner.setIndeterminateTintList(ColorStateList.valueOf(pal.chipFg));
                    int spinSize = Math.round(12f * density);
                    LinearLayout.LayoutParams spinLp = new LinearLayout.LayoutParams(spinSize, spinSize);
                    spinLp.rightMargin = Math.round(6f * density);
                    busyPill.addView(spinner, spinLp);

                    TextView busyLabel = new TextView(uiCtx);
                    busyLabel.setText(chip.label);
                    busyLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    busyLabel.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                    busyLabel.setTextColor(pal.chipFg);
                    busyLabel.setSingleLine(true);
                    busyPill.addView(busyLabel, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                    busyPill.setEnabled(false);
                    itemsRow.addView(busyPill, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
                } else {
                    int fill = isActive ? pal.selectedChipBg : idleChipBg;
                    int fg = isActive ? pal.selectedChipFg : pal.chipFg;
                    TextView chipBtn = createChipButton(
                            uiCtx, density, chip.label, fill, fg, pal.rippleColor);
                    chipBtn.setAlpha(anyBusy ? 0.45f : 1f);
                    chipBtn.setEnabled(!anyBusy);
                    final String selectedId = chip.id;
                    chipBtn.setOnClickListener(v -> {
                        performTick(v);
                        callback.onSelectChip(selectedId);
                    });
                    itemsRow.addView(chipBtn, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, chipH));
                }
            }
        }

        int childCount = itemsRow.getChildCount();
        for (int i = 0; i < childCount - 1; i++) {
            View child = itemsRow.getChildAt(i);
            if (child.getLayoutParams() instanceof LinearLayout.LayoutParams clp) {
                clp.rightMargin = gapPx;
            }
        }

        tray.addView(scroll, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
    }

    private static TextView createChipButton(
            Context uiCtx,
            float density,
            String text,
            int fillColor,
            int textColor,
            int rippleColor) {
        TextView btn = new TextView(uiCtx);
        btn.setText(text);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setTextColor(textColor);
        btn.setSingleLine(true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Math.round(13f * density), 0, Math.round(13f * density), 0);
        btn.setBackground(chipPillBg(fillColor, rippleColor, 999f * density));
        return btn;
    }

    private static void performTick(View v) {
        try {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        } catch (Throwable ignored) {
            // Haptics are optional.
        }
    }

    private static void scheduleThemeRefresh(
            View rootTray,
            LinearLayout targetCapsule,
            int targetHeight,
            View toolbarHeader,
            Context uiCtx,
            float density,
            List<ChipItem> chips,
            String activeId,
            boolean showOriginal,
            String autoResumeLabel,
            ActionCallback callback,
            Runnable onDismiss,
            boolean isStacked) {
        cancelThemeRefresh();
        final WeakReference<View> rootRef = new WeakReference<View>(rootTray);
        final WeakReference<LinearLayout> capsuleRef = new WeakReference<LinearLayout>(targetCapsule);
        final WeakReference<View> headerRef = new WeakReference<View>(toolbarHeader);
        themeRefreshRunnable = () -> {
            themeRefreshRunnable = null;
            View root = rootRef.get();
            LinearLayout capsule = capsuleRef.get();
            View header = headerRef.get();
            if (root == null || capsule == null || header == null
                    || activeChipRef == null || activeChipRef.get() != root
                    || !root.isAttachedToWindow()
                    || !header.isAttachedToWindow() || !header.isShown()
                    || activeBusyId != null) {
                return;
            }
            RamblerWidgetThemeHelper.ToolbarChipPalette fresh =
                    RamblerWidgetThemeHelper.resolveToolbarChipColors(header);
            int freshBar = isStacked ? fresh.stackedBarBg : fresh.barBg;
            int freshChip = isStacked ? fresh.stackedChipBg : fresh.chipBg;
            if (freshBar != activeBarBg || freshChip != activeChipBg) {
                activeBarBg = freshBar;
                activeChipBg = freshChip;
                applyTrayBackground(capsule, freshBar, targetHeight);
                populateTray(
                        capsule, uiCtx, density, fresh,
                        chips, activeId, null, showOriginal, autoResumeLabel,
                        callback, onDismiss, isStacked);
            }
        };
        MAIN.postDelayed(themeRefreshRunnable, THEME_REFRESH_DELAY_MS);
    }

    private static void cancelThemeRefresh() {
        if (themeRefreshRunnable != null) {
            MAIN.removeCallbacks(themeRefreshRunnable);
            themeRefreshRunnable = null;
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
        cancelThemeRefresh();
    }

    private static void dismissOnMain(boolean animate, boolean notifyCallback) {
        cancelTimer();
        cancelThemeRefresh();
        clearTrackedHeaderListeners();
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

    private static View pickView(WeakReference<View> ref) {
        return ref == null ? null : ref.get();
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

    private static float safeDensity(Context ctx) {
        if (ctx == null || ctx.getResources() == null
                || ctx.getResources().getDisplayMetrics() == null) {
            return 1f;
        }
        float d = ctx.getResources().getDisplayMetrics().density;
        return d > 0f ? d : 1f;
    }

    private static RippleDrawable chipPillBg(int fillColor, int rippleColor, float radiusPx) {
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

    private static final class BalanceScrollView extends HorizontalScrollView {
        private final int balanceRightPadPx;

        BalanceScrollView(Context context, int balanceRightPadPx) {
            super(context);
            this.balanceRightPadPx = Math.max(0, balanceRightPadPx);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (balanceRightPadPx > 0
                    && getChildCount() > 0
                    && getChildAt(0) instanceof LinearLayout row) {
                if (row.getPaddingRight() != 0) {
                    row.setPadding(0, 0, 0, 0);
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                int contentW = 0;
                for (int i = 0; i < row.getChildCount(); i++) {
                    View child = row.getChildAt(i);
                    if (child.getVisibility() == View.GONE) {
                        continue;
                    }
                    contentW += child.getMeasuredWidth();
                    if (child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
                        contentW += mlp.leftMargin + mlp.rightMargin;
                    }
                }
                int availW = MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight();
                int idealRightPad = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                        ? 0
                        : Math.max(0, Math.min(balanceRightPadPx, availW - contentW));
                if (row.getPaddingRight() != idealRightPad) {
                    row.setPadding(0, 0, idealRightPad, 0);
                    super.onMeasure(widthMeasureSpec, heightMeasureSpec);
                }
                return;
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    private static final class CloseGlyphView extends View {
        private final Paint icon = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;

        CloseGlyphView(Context ctx, int fillColor, int fgColor, int rippleColor, float density) {
            super(ctx);
            this.density = density;
            icon.setColor(fgColor);
            icon.setStyle(Paint.Style.STROKE);
            icon.setStrokeWidth(2f * density);
            icon.setStrokeCap(Paint.Cap.ROUND);

            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(fillColor);
            GradientDrawable mask = new GradientDrawable();
            mask.setShape(GradientDrawable.OVAL);
            mask.setColor(Color.WHITE);
            setBackground(new RippleDrawable(ColorStateList.valueOf(rippleColor), circle, mask));
            setFocusable(true);
            setClickable(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() * 0.5f;
            float cy = getHeight() * 0.5f;
            float arm = 5f * density;
            canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, icon);
            canvas.drawLine(cx + arm, cy - arm, cx - arm, cy + arm, icon);
        }

        @Override
        public CharSequence getAccessibilityClassName() {
            return "android.widget.Button";
        }
    }
}
