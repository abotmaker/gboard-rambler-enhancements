package dev.abotmaker.ramblerenhancements;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroupOverlay;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

import java.lang.ref.WeakReference;

/**
 * Lightweight {@link ViewGroupOverlay} drawable rendered on top of Gboard's
 * {@code SoftKeyboardView} during an active Spacebar hold-to-talk gesture.
 *
 * <p>Dims the keyboard keys with a subtle themed scrim (leaving Rambler's waveform strip bright
 * above the keyboard) and shows animated pill targets for sliding left to cancel and sliding up
 * to lock hands-free listening. Cleans itself up automatically on release, cancel, or detach so
 * keys can never remain dimmed.</p>
 */
final class RamblerSpacebarGestureOverlay extends Drawable {
    static final int ARMED_NONE = 0;
    static final int ARMED_CANCEL = 1;
    static final int ARMED_LOCK = 2;

    private static final int CANCEL_ACCENT_COLOR = 0xFFFF614F;
    private static final int FALLBACK_DARK_SCRIM = 0xFF14161A;
    private static final int FALLBACK_LIGHT_SCRIM = 0xFFE9ECF2;
    private static final int FALLBACK_DARK_FG = 0xFFEAECEF;
    private static final int FALLBACK_LIGHT_FG = 0xFF1F2329;
    private static final int FALLBACK_LOCK_ACCENT = 0xFF7FA6E8;

    private static final float SCRIM_MAX_ALPHA = 0.56f;
    private static final long SHOW_ANIM_MS = 140L;
    private static final long HIDE_ANIM_MS = 160L;

    private final WeakReference<ViewGroup> hostRef;
    private final float density;
    private final int scrimBaseColor;
    private final int surfaceColor;
    private final int fgColor;
    private final int strokeColor;
    private final int lockAccentColor;
    private final int cancelAccentColor;
    private final boolean isDarkTheme;

    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pillStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF pillRect = new RectF();
    private final RectF shackleRect = new RectF();
    private final RectF bodyRect = new RectF();
    private final Path chevronPath = new Path();

    private final String cancelLabel;
    private final String lockLabel;

    private float anchorX;
    private float anchorY;
    private float cancelProgress;
    private float lockProgress;
    private int armedState = ARMED_NONE;
    private float visibilityAlpha;
    private float dismissScale = 1f;
    private boolean attached;
    private boolean dismissing;
    private ValueAnimator animator;

    private RamblerSpacebarGestureOverlay(ViewGroup host, float startX, float startY) {
        this.hostRef = new WeakReference<ViewGroup>(host);
        Context ctx = host.getContext();
        this.density = ctx.getResources() != null
                ? Math.max(1f, ctx.getResources().getDisplayMetrics().density)
                : 3f;
        this.anchorX = startX;
        this.anchorY = startY;

        int resolvedFg = RamblerWidgetThemeHelper.resolveControlColor(host);
        this.isDarkTheme = calcLuminance(resolvedFg) > 0.45;
        this.fgColor = resolvedFg != 0
                ? resolvedFg
                : (isDarkTheme ? FALLBACK_DARK_FG : FALLBACK_LIGHT_FG);
        this.scrimBaseColor = isDarkTheme ? FALLBACK_DARK_SCRIM : FALLBACK_LIGHT_SCRIM;
        this.surfaceColor = isDarkTheme ? 0xE6282B32 : 0xF0FFFFFF;
        this.strokeColor = isDarkTheme ? 0x38FFFFFF : 0x22000000;
        this.lockAccentColor = resolveListeningAccent(ctx, isDarkTheme);
        this.cancelAccentColor = CANCEL_ACCENT_COLOR;

        this.cancelLabel = RamblerText.get(ctx, R.string.rambler_spacebar_gesture_cancel);
        this.lockLabel = RamblerText.get(ctx, R.string.rambler_spacebar_gesture_lock);

        scrimPaint.setStyle(Paint.Style.FILL);
        pillFillPaint.setStyle(Paint.Style.FILL);
        pillStrokePaint.setStyle(Paint.Style.STROKE);
        pillStrokePaint.setStrokeWidth(1.2f * density);

        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        iconPaint.setStrokeJoin(Paint.Join.ROUND);
        iconPaint.setStrokeWidth(2.0f * density);

        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        trackPaint.setStrokeWidth(2.5f * density);

        labelPaint.setTextSize(12.5f * density);
        labelPaint.setFakeBoldText(true);
        labelPaint.setTextAlign(Paint.Align.CENTER);
    }

    static RamblerSpacebarGestureOverlay attach(ViewGroup host, float startX, float startY) {
        if (host == null || host.getWidth() <= 0 || host.getHeight() <= 0) {
            return null;
        }
        try {
            RamblerSpacebarGestureOverlay overlay =
                    new RamblerSpacebarGestureOverlay(host, startX, startY);
            overlay.setBounds(0, 0, host.getWidth(), host.getHeight());
            ViewGroupOverlay viewOverlay = host.getOverlay();
            if (viewOverlay == null) {
                return null;
            }
            viewOverlay.add(overlay);
            overlay.attached = true;
            overlay.animateTo(1f, SHOW_ANIM_MS, false, false);
            return overlay;
        } catch (Throwable ignored) {
            return null;
        }
    }

    boolean matchesHost(ViewGroup host) {
        return attached && !dismissing && host != null && hostRef.get() == host;
    }

    void update(float cancelProgress, float lockProgress, int armedState) {
        if (!attached || dismissing) {
            return;
        }
        this.cancelProgress = clamp01(cancelProgress);
        this.lockProgress = clamp01(lockProgress);
        this.armedState = armedState;
        ViewGroup host = hostRef.get();
        if (host != null && host.getWidth() > 0 && host.getHeight() > 0) {
            setBounds(0, 0, host.getWidth(), host.getHeight());
        }
        invalidateSelf();
    }

    void dismiss(boolean confirmed) {
        if (!attached || dismissing) {
            return;
        }
        dismissing = true;
        if (confirmed) {
            dismissScale = 1.18f;
        }
        animateTo(0f, HIDE_ANIM_MS, true, confirmed);
    }

    void removeImmediately() {
        cancelAnimator();
        attached = false;
        dismissing = true;
        detachFromHost();
    }

    private void animateTo(float targetAlpha, long durationMs, boolean detachOnEnd, boolean pop) {
        cancelAnimator();
        float startAlpha = visibilityAlpha;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(durationMs);
        anim.setInterpolator(pop ? new OvershootInterpolator(1.2f) : new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float f = a.getAnimatedFraction();
            visibilityAlpha = startAlpha + (targetAlpha - startAlpha) * f;
            if (detachOnEnd) {
                dismissScale = pop ? (1f + 0.16f * (1f - Math.abs(f - 0.35f))) : (1f - 0.08f * f);
            }
            invalidateSelf();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (detachOnEnd) {
                    attached = false;
                    detachFromHost();
                }
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                if (detachOnEnd && !attached) {
                    detachFromHost();
                }
            }
        });
        animator = anim;
        anim.start();
    }

    private void cancelAnimator() {
        ValueAnimator current = animator;
        if (current != null) {
            animator = null;
            current.cancel();
        }
    }

    private void detachFromHost() {
        ViewGroup host = hostRef.get();
        if (host != null) {
            try {
                host.getOverlay().remove(this);
            } catch (Throwable ignored) {
                // Safe no-op if host already detached.
            }
        }
    }

    @Override
    public void draw(Canvas canvas) {
        if (!attached || visibilityAlpha <= 0.005f) {
            return;
        }
        Rect b = getBounds();
        float w = b.width();
        float h = b.height();
        if (w <= 0f || h <= 0f) {
            return;
        }

        // 1. Subtle scrim to dim underlying keys while keeping Rambler's header strip bright.
        int scrimAlpha = Math.round(255f * SCRIM_MAX_ALPHA * visibilityAlpha);
        scrimPaint.setColor(applyAlpha(scrimBaseColor, scrimAlpha));
        canvas.drawRect(b, scrimPaint);

        float margin = 18f * density;
        float thumbX = clamp(anchorX, margin + 40f * density, w - margin - 20f * density);
        float thumbY = clamp(anchorY, h * 0.42f, h - margin - 18f * density);

        float cancelTargetX = clamp(thumbX - Math.max(82f * density, w * 0.30f), margin + 46f * density, thumbX - 64f * density);
        float cancelTargetY = thumbY;

        float lockTargetX = thumbX;
        float lockTargetY = clamp(thumbY - Math.max(72f * density, h * 0.42f), margin + 28f * density, thumbY - 56f * density);

        // 2. Subtle directional tracks from thumb anchor toward cancel / lock pills.
        float trackAlpha = (1f - 0.15f * visibilityAlpha) * visibilityAlpha;
        if (armedState != ARMED_LOCK) {
            int cColor = blendColor(fgColor, cancelAccentColor, cancelProgress);
            trackPaint.setColor(applyAlpha(cColor, Math.round(255f * (0.18f + 0.50f * cancelProgress) * trackAlpha)));
            canvas.drawLine(thumbX - 28f * density, thumbY, cancelTargetX + 44f * density, cancelTargetY, trackPaint);
            drawLeftChevron(canvas, (thumbX + cancelTargetX) * 0.5f, thumbY, cColor,
                    Math.round(255f * (0.45f + 0.55f * cancelProgress) * visibilityAlpha));
        }
        if (armedState != ARMED_CANCEL) {
            int lColor = blendColor(fgColor, lockAccentColor, lockProgress);
            trackPaint.setColor(applyAlpha(lColor, Math.round(255f * (0.18f + 0.50f * lockProgress) * trackAlpha)));
            canvas.drawLine(thumbX, thumbY - 22f * density, lockTargetX, lockTargetY + 28f * density, trackPaint);
            drawUpChevron(canvas, thumbX, (thumbY + lockTargetY) * 0.5f, lColor,
                    Math.round(255f * (0.45f + 0.55f * lockProgress) * visibilityAlpha));
        }

        // 3. Cancel pill (left).
        float cancelFade = armedState == ARMED_LOCK ? 0.28f : (1f - 0.35f * lockProgress);
        float cancelScale = (1f + 0.12f * cancelProgress) * (armedState == ARMED_CANCEL ? dismissScale : 1f);
        drawCancelPill(canvas, cancelTargetX, cancelTargetY, cancelProgress,
                visibilityAlpha * cancelFade, cancelScale, armedState == ARMED_CANCEL);

        // 4. Lock pill (top).
        float lockFade = armedState == ARMED_CANCEL ? 0.28f : (1f - 0.35f * cancelProgress);
        float lockScale = (1f + 0.12f * lockProgress) * (armedState == ARMED_LOCK ? dismissScale : 1f);
        drawLockPill(canvas, lockTargetX, lockTargetY, lockProgress,
                visibilityAlpha * lockFade, lockScale, armedState == ARMED_LOCK);
    }

    private void drawCancelPill(
            Canvas canvas, float cx, float cy, float progress, float alpha, float scale, boolean armed) {
        if (alpha <= 0.01f) {
            return;
        }
        float pillW = 92f * density;
        float pillH = 40f * density;
        float slideX = cx + (progress * 10f * density);

        int accentFill = blendColor(surfaceColor, cancelAccentColor, armed ? 0.94f : progress * 0.42f);
        int contentColor = armed ? Color.WHITE : blendColor(fgColor, cancelAccentColor, progress);
        int border = armed ? cancelAccentColor : blendColor(strokeColor, cancelAccentColor, progress * 0.85f);

        canvas.save();
        canvas.translate(slideX, cy);
        canvas.scale(scale, scale);

        pillRect.set(-pillW * 0.5f, -pillH * 0.5f, pillW * 0.5f, pillH * 0.5f);
        pillFillPaint.setColor(scaleAlpha(accentFill, alpha));
        canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillFillPaint);

        pillStrokePaint.setColor(scaleAlpha(border, alpha));
        canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillStrokePaint);

        // X icon on the left side of the pill.
        float iconCx = -pillW * 0.5f + 22f * density;
        float arm = 5.5f * density;
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setColor(applyAlpha(contentColor, Math.round(255f * alpha)));
        canvas.drawLine(iconCx - arm, -arm, iconCx + arm, arm, iconPaint);
        canvas.drawLine(iconCx + arm, -arm, iconCx - arm, arm, iconPaint);

        labelPaint.setColor(applyAlpha(contentColor, Math.round(255f * alpha)));
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float textY = -(fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(cancelLabel, 10f * density, textY, labelPaint);

        canvas.restore();
    }

    private void drawLockPill(
            Canvas canvas, float cx, float cy, float progress, float alpha, float scale, boolean armed) {
        if (alpha <= 0.01f) {
            return;
        }
        float pillW = 86f * density;
        float pillH = 40f * density;
        float slideY = cy + (progress * 8f * density);

        int accentFill = blendColor(surfaceColor, lockAccentColor, armed ? 0.94f : progress * 0.42f);
        int contentColor = armed ? contrastTextOn(lockAccentColor)
                : blendColor(fgColor, lockAccentColor, progress);
        int border = armed ? lockAccentColor : blendColor(strokeColor, lockAccentColor, progress * 0.85f);

        canvas.save();
        canvas.translate(cx, slideY);
        canvas.scale(scale, scale);

        pillRect.set(-pillW * 0.5f, -pillH * 0.5f, pillW * 0.5f, pillH * 0.5f);
        pillFillPaint.setColor(scaleAlpha(accentFill, alpha));
        canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillFillPaint);

        pillStrokePaint.setColor(scaleAlpha(border, alpha));
        canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, pillStrokePaint);

        // Animated padlock icon (shackle lowers/closes smoothly as progress -> 1).
        float iconCx = -pillW * 0.5f + 22f * density;
        int iconColor = applyAlpha(contentColor, Math.round(255f * alpha));
        iconPaint.setColor(iconColor);
        float shackleLift = (1f - progress) * 3.0f * density;
        float shackleW = 4.6f * density;
        shackleRect.set(
                iconCx - shackleW,
                -8.5f * density - shackleLift,
                iconCx + shackleW,
                1.0f * density - shackleLift);
        iconPaint.setStyle(Paint.Style.STROKE);
        canvas.drawArc(shackleRect, 180f, armed ? 180f : (140f + 40f * progress), false, iconPaint);
        canvas.drawLine(iconCx - shackleW, -3.5f * density - shackleLift,
                iconCx - shackleW, -0.5f * density, iconPaint);
        if (armed || progress > 0.65f) {
            canvas.drawLine(iconCx + shackleW, -3.5f * density - shackleLift,
                    iconCx + shackleW, -0.5f * density, iconPaint);
        }

        bodyRect.set(iconCx - 6.2f * density, -0.5f * density,
                iconCx + 6.2f * density, 8.2f * density);
        iconPaint.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(bodyRect, 2.2f * density, 2.2f * density, iconPaint);

        labelPaint.setColor(iconColor);
        Paint.FontMetrics fm = labelPaint.getFontMetrics();
        float textY = -(fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(lockLabel, 9f * density, textY, labelPaint);

        canvas.restore();
    }

    private void drawLeftChevron(Canvas canvas, float cx, float cy, int color, int alpha) {
        float s = 4.5f * density;
        chevronPath.reset();
        chevronPath.moveTo(cx + s, cy - s);
        chevronPath.lineTo(cx - s * 0.4f, cy);
        chevronPath.lineTo(cx + s, cy + s);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setColor(applyAlpha(color, alpha));
        canvas.drawPath(chevronPath, iconPaint);
    }

    private void drawUpChevron(Canvas canvas, float cx, float cy, int color, int alpha) {
        float s = 4.5f * density;
        chevronPath.reset();
        chevronPath.moveTo(cx - s, cy + s * 0.6f);
        chevronPath.lineTo(cx, cy - s * 0.8f);
        chevronPath.lineTo(cx + s, cy + s * 0.6f);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setColor(applyAlpha(color, alpha));
        canvas.drawPath(chevronPath, iconPaint);
    }

    private static int resolveListeningAccent(Context context, boolean dark) {
        try {
            RamblerWaveformSettings.SettingsSnapshot snap = RamblerWaveformSettings.snapshot(context);
            String raw = snap.getListeningColorValue();
            if (raw != null && raw.startsWith("#")) {
                return Color.parseColor(raw);
            }
        } catch (Throwable ignored) {
            // Fall back to default accent below.
        }
        return dark ? FALLBACK_LOCK_ACCENT : 0xFF1A73E8;
    }

    private static int contrastTextOn(int bg) {
        return calcLuminance(bg) > 0.55 ? Color.parseColor("#111318") : Color.WHITE;
    }

    private static double calcLuminance(int color) {
        double r = Color.red(color) / 255.0;
        double g = Color.green(color) / 255.0;
        double b = Color.blue(color) / 255.0;
        r = r <= 0.03928 ? r / 12.92 : Math.pow((r + 0.055) / 1.055, 2.4);
        g = g <= 0.03928 ? g / 12.92 : Math.pow((g + 0.055) / 1.055, 2.4);
        b = b <= 0.03928 ? b / 12.92 : Math.pow((b + 0.055) / 1.055, 2.4);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static int applyAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (clampInt(alpha, 0, 255) << 24);
    }

    private static int scaleAlpha(int color, float factor) {
        int base = Color.alpha(color);
        return applyAlpha(color, Math.round(base * clamp01(factor)));
    }

    private static int blendColor(int from, int to, float ratio) {
        float t = clamp01(ratio);
        float inv = 1f - t;
        int a = Math.round(Color.alpha(from) * inv + Color.alpha(to) * t);
        int r = Math.round(Color.red(from) * inv + Color.red(to) * t);
        int g = Math.round(Color.green(from) * inv + Color.green(to) * t);
        int b = Math.round(Color.blue(from) * inv + Color.blue(to) * t);
        return Color.argb(a, r, g, b);
    }

    private static float clamp(float value, float min, float max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp01(float value) {
        return Math.max(0f, Math.min(1f, value));
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public void setAlpha(int alpha) {
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
