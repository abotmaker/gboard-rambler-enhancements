package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Shows on the keyboard's mic which engine a dictation will use. Google Rambler keeps Gboard's own
 * icon; the other two swap its sparkle for a small "A" (Automatic) or a small phone (On this phone).
 */
public final class RamblerMicIcon {
    private static final String TAG = "RamblerMicIcon";
    /** Gboard's mark for the mic that starts Rambler. Its other mics are plain voice typing. */
    static final int FLAG_RAMBLER_MIC = 0x40;
    /** Icons are compared at this many pixels a side. */
    private static final int PICTURE_SIZE = 48;

    /** One mic on the toolbar: Gboard's icon, and ours while it is shown instead. */
    private static final class Shown {
        /** Gboard's Rambler icon, or null while the view shows some other icon. */
        Drawable original;
        MicDrawable ours;
        /** The last icon that was not Rambler's, so it is compared once and not on every frame. */
        Drawable other;
        WeakReference<View> key;
        boolean described;
        Watcher watcher;
    }

    /**
     * Gboard sometimes puts its own icon back on the same mic without saying so, such as when the
     * next app's text box is opened. This notices before the frame with it is drawn. It goes on
     * watching while the view shows another icon, because Rambler's can come back just as quietly.
     */
    private static final class Watcher
            implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private final WeakReference<ImageView> iconRef;
        private ViewTreeObserver observer;

        Watcher(ImageView icon) {
            iconRef = new WeakReference<ImageView>(icon);
            icon.addOnAttachStateChangeListener(this);
            if (icon.isAttachedToWindow()) {
                onViewAttachedToWindow(icon);
            }
        }

        @Override
        public void onViewAttachedToWindow(View view) {
            stopObserving();
            observer = view.getViewTreeObserver();
            observer.addOnPreDrawListener(this);
        }

        @Override
        public void onViewDetachedFromWindow(View view) {
            stopObserving();
        }

        @Override
        public boolean onPreDraw() {
            ImageView icon = iconRef.get();
            Shown shown = icon == null ? null : SHOWN.get(icon);
            if (shown != null && isReplaced(icon, shown)) {
                try {
                    follow(icon, shown,
                            RamblerEnhancementsSettings.readVoiceEngine(icon.getContext()));
                } catch (Throwable t) {
                    forget(icon);
                    RamblerLog.w(TAG, "Mic icon left as it is", t);
                }
            }
            return true;
        }

        private void stopObserving() {
            if (observer != null && observer.isAlive()) {
                observer.removeOnPreDrawListener(this);
            }
            observer = null;
        }

        void stop() {
            stopObserving();
            ImageView icon = iconRef.get();
            if (icon != null) {
                icon.removeOnAttachStateChangeListener(this);
            }
        }
    }

    // Main thread only.
    private static final Map<ImageView, Shown> SHOWN = new WeakHashMap<ImageView, Shown>();

    private RamblerMicIcon() {
    }

    /** Called by Gboard's voice button each time its view is bound. */
    public static void onMicShown(View key, Object provider) {
        try {
            ImageView icon = key == null ? null : findIcon(key);
            if (icon == null) {
                return;
            }
            Shown shown = SHOWN.get(icon);
            if (shown == null) {
                shown = new Shown();
                SHOWN.put(icon, shown);
                shown.watcher = new Watcher(icon);
            }
            shown.key = new WeakReference<View>(key);
            Drawable current = icon.getDrawable();
            if (current != shown.ours) {
                // Gboard's flag can still be off here while its Rambler icon is already back.
                take(icon, shown, current, startsRambler(provider));
            }
            if (shown.original != null) {
                apply(icon, shown, RamblerEnhancementsSettings.readVoiceEngine(key.getContext()));
            }
        } catch (Throwable t) {
            RamblerLog.w(TAG, "Mic icon left as it is", t);
        }
    }

    /** Remembers the icon Gboard just set, as Rambler's or as another one that is left alone. */
    private static void take(ImageView icon, Shown shown, Drawable current, boolean flagged) {
        boolean rambler = isRamblerIcon(current, shown, flagged);
        shown.ours = null;
        shown.original = rambler ? current : null;
        shown.other = rambler ? null : current;
        if (!rambler) {
            describe(icon, shown, 0);
        }
    }

    private static boolean isRamblerIcon(Drawable current, Shown shown, boolean flagged) {
        return flagged
                || looksLike(current, new MicDrawable(
                        RamblerEnhancementsSettings.VOICE_ENGINE_RAMBLER, Color.BLACK, 1, 1))
                || shown.original != null && looksLike(current, shown.original);
    }

    /** Follows a change of the engine setting on the mics that are still on the toolbar. */
    static void refresh(Context context) {
        if (context == null || SHOWN.isEmpty()) {
            return;
        }
        try {
            String engine = RamblerEnhancementsSettings.readVoiceEngine(context);
            for (Map.Entry<ImageView, Shown> entry
                    : new ArrayList<Map.Entry<ImageView, Shown>>(SHOWN.entrySet())) {
                if (entry.getKey() != null) {
                    follow(entry.getKey(), entry.getValue(), engine);
                }
            }
        } catch (Throwable t) {
            RamblerLog.w(TAG, "Mic icon not refreshed", t);
        }
    }

    private static void forget(ImageView icon) {
        Shown shown = SHOWN.remove(icon);
        if (shown != null && shown.watcher != null) {
            shown.watcher.stop();
            shown.watcher = null;
        }
    }

    private static boolean isReplaced(ImageView icon, Shown shown) {
        Drawable current = icon.getDrawable();
        // Gboard empties the view for a moment before it sets the next icon.
        return current != null && current != shown.other
                && current != (shown.ours != null ? shown.ours : shown.original);
    }

    private static void follow(ImageView icon, Shown shown, String engine) {
        if (icon.getDrawable() == null) {
            return;
        }
        if (isReplaced(icon, shown)) {
            take(icon, shown, icon.getDrawable(), false);
        }
        if (shown.original != null) {
            apply(icon, shown, engine);
        }
    }

    private static void apply(ImageView icon, Shown shown, String engine) {
        boolean cloud = RamblerEnhancementsSettings.VOICE_ENGINE_RAMBLER.equals(engine);
        if (cloud) {
            if (shown.ours != null) {
                shown.ours = null;
                icon.setImageDrawable(shown.original);
            }
        } else if (shown.ours == null || !engine.equals(shown.ours.engine)) {
            Drawable from = shown.original;
            MicDrawable next = new MicDrawable(
                    engine,
                    colorOf(from, icon),
                    from.getIntrinsicWidth() > 0 ? from.getIntrinsicWidth() : dp(icon, 24),
                    from.getIntrinsicHeight() > 0 ? from.getIntrinsicHeight() : dp(icon, 24));
            shown.ours = next;
            icon.setImageDrawable(next);
        }
        describe(icon, shown, cloud ? 0 : engineName(engine));
    }

    private static void describe(ImageView icon, Shown shown, int nameRes) {
        if (Build.VERSION.SDK_INT < 30 || nameRes == 0 && !shown.described) {
            return;
        }
        View key = shown.key == null ? null : shown.key.get();
        if (key == null) {
            return;
        }
        key.setStateDescription(nameRes == 0 ? null : RamblerText.get(icon.getContext(), nameRes));
        shown.described = nameRes != 0;
    }

    /** The colour Gboard's icon is really drawn in, so ours matches any keyboard theme. */
    private static int colorOf(Drawable drawable, ImageView icon) {
        int best = 0;
        for (int pixel : pixelsOf(drawable)) {
            if (Color.alpha(pixel) > Color.alpha(best)) {
                best = pixel;
            }
        }
        return Color.alpha(best) >= 64
                ? best : RamblerWidgetThemeHelper.resolveControlColor(icon);
    }

    private static int[] pixelsOf(Drawable drawable) {
        int size = PICTURE_SIZE;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Rect bounds = drawable.copyBounds();
        try {
            drawable.setBounds(0, 0, size, size);
            drawable.draw(new Canvas(bitmap));
        } finally {
            drawable.setBounds(bounds);
        }
        int[] pixels = new int[size * size];
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size);
        bitmap.recycle();
        return pixels;
    }

    /**
     * The same picture, in whatever colour and up to a pixel aside, as Gboard rounds the size of
     * its icon. The plain mic has no sparkle and sits further left.
     */
    private static boolean looksLike(Drawable a, Drawable b) {
        int[] first = pixelsOf(a);
        int[] second = pixelsOf(b);
        return unmatched(first, second) + unmatched(second, first) <= first.length / 100;
    }

    private static int unmatched(int[] pixels, int[] others) {
        int count = 0;
        for (int i = 0; i < pixels.length; i++) {
            if (Color.alpha(pixels[i]) >= 64 && !isDrawnNear(others, i)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isDrawnNear(int[] pixels, int index) {
        int column = index % PICTURE_SIZE;
        int row = index / PICTURE_SIZE;
        for (int y = Math.max(0, row - 1); y <= Math.min(PICTURE_SIZE - 1, row + 1); y++) {
            for (int x = Math.max(0, column - 1); x <= Math.min(PICTURE_SIZE - 1, column + 1); x++) {
                if (Color.alpha(pixels[y * PICTURE_SIZE + x]) >= 64) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int engineName(String engine) {
        return RamblerEnhancementsSettings.VOICE_ENGINE_AUTO.equals(engine)
                ? R.string.rambler_local_asr_engine_auto
                : R.string.rambler_local_asr_engine_local;
    }

    private static boolean startsRambler(Object provider) throws ReflectiveOperationException {
        String name = RamblerDynamicConfig.MIC_KEY_FLAGS_FIELD;
        if (provider == null || name == null || name.isEmpty()) {
            return false;
        }
        Field flags = provider.getClass().getDeclaredField(name);
        flags.setAccessible(true);
        return (flags.getInt(provider) & FLAG_RAMBLER_MIC) != 0;
    }

    private static ImageView findIcon(View view) {
        if (view.getVisibility() != View.VISIBLE) {
            return null;
        }
        if (view instanceof ImageView) {
            return ((ImageView) view).getDrawable() != null ? (ImageView) view : null;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView found = findIcon(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static int dp(View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }

    /** The same icon for the settings page. */
    static Drawable forSettings(Context context, String engine, int color) {
        int size = Math.round(24 * context.getResources().getDisplayMetrics().density);
        return new MicDrawable(engine, color, size, size);
    }

    static final float PHONE_WIDTH = 220f;
    static final float PHONE_HEIGHT = 380f;

    /** A small phone, {@link #PHONE_WIDTH} wide. The sign for "your voice stays here". */
    static Path phone(float left, float top) {
        // Thicker above and below the screen, or it reads as a zero.
        Path path = new Path();
        path.setFillType(Path.FillType.EVEN_ODD);
        path.addRoundRect(new RectF(0, 0, PHONE_WIDTH, PHONE_HEIGHT), 48, 48, Path.Direction.CW);
        path.addRect(new RectF(52, 72, 168, 276), Path.Direction.CW);
        path.addRoundRect(new RectF(78, 312, 142, 344), 16, 16, Path.Direction.CW);
        path.offset(left, top);
        return path;
    }

    /** Gboard's mic shape with a mark at the top right that names the engine. */
    static final class MicDrawable extends Drawable {
        private static final float VIEWPORT = 960f;
        /** Gboard shifts its Rambler mic 2 dp to the right so mic and mark look centred. */
        private static final float SHIFT = 80f;

        final String engine;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int width;
        private final int height;
        private final int baseColor;
        private final RectF body = new RectF(240, 120, 480, 600);
        private final RectF cup = new RectF(120, 246, 594, 720);
        private final Path mark;
        private ColorStateList tint;
        private int alpha = 255;

        MicDrawable(String engine, int color, int width, int height) {
            this.engine = engine;
            this.baseColor = color;
            this.width = width;
            this.height = height;
            this.mark = markFor(engine);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        private static Path markFor(String engine) {
            Path path = new Path();
            if (RamblerEnhancementsSettings.VOICE_ENGINE_LOCAL.equals(engine)) {
                return phone(630, 24);
            }
            if (RamblerEnhancementsSettings.VOICE_ENGINE_AUTO.equals(engine)) {
                path.moveTo(622, 368);
                path.lineTo(740, 76);
                path.lineTo(858, 368);
                path.moveTo(664, 272);
                path.lineTo(816, 272);
                return path;
            }
            // Gboard's own sparkle.
            path.moveTo(740, 400);
            path.rQuadTo(-6, 0, -8, -6);
            path.rQuadTo(-16, -61, -60.5f, -105.5f);
            path.rQuadTo(-44.5f, -44.5f, -105.5f, -60.5f);
            path.rQuadTo(-6, -2, -6, -8);
            path.rQuadTo(0, -7, 6, -8);
            path.rQuadTo(61, -16, 105.5f, -60.5f);
            path.rQuadTo(44.5f, -44.5f, 60.5f, -105.5f);
            path.rQuadTo(2, -6, 8, -6);
            path.rQuadTo(7, 0, 8, 6);
            path.rQuadTo(17, 61, 61, 105.5f);
            path.rQuadTo(44, 44.5f, 105, 60.5f);
            path.rQuadTo(6, 1, 6, 8);
            path.rQuadTo(0, 6, -6, 8);
            path.rQuadTo(-61, 16, -105.5f, 60.5f);
            path.rQuadTo(-44.5f, 44.5f, -60.5f, 105.5f);
            path.rQuadTo(-1, 6, -8, 6);
            path.close();
            return path;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect bounds = getBounds();
            float size = Math.min(bounds.width(), bounds.height());
            if (size <= 0f) {
                return;
            }
            int color = tint != null
                    ? tint.getColorForState(getState(), tint.getDefaultColor()) : baseColor;
            paint.setColor(color);
            paint.setAlpha(Math.round((color >>> 24) * (alpha / 255f)));
            int save = canvas.save();
            canvas.translate(bounds.exactCenterX() - size / 2f, bounds.exactCenterY() - size / 2f);
            canvas.scale(size / VIEWPORT, size / VIEWPORT);
            canvas.translate(SHIFT, 0f);

            paint.setStyle(Paint.Style.FILL);
            canvas.drawRoundRect(body, 120, 120, paint);
            // One path, so a see-through colour is not darker where the parts meet.
            Path stand = new Path();
            stand.addArc(cup, 9, 162);
            stand.moveTo(357, 720);
            stand.lineTo(357, 840);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(80);
            canvas.drawPath(stand, paint);

            if (RamblerEnhancementsSettings.VOICE_ENGINE_AUTO.equals(engine)) {
                paint.setStrokeWidth(68);
                canvas.drawPath(mark, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                canvas.drawPath(mark, paint);
            }
            canvas.restoreToCount(save);
        }

        @Override
        public int getIntrinsicWidth() {
            return width;
        }

        @Override
        public int getIntrinsicHeight() {
            return height;
        }

        @Override
        public boolean isStateful() {
            return tint != null && tint.isStateful();
        }

        @Override
        protected boolean onStateChange(int[] state) {
            invalidateSelf();
            return isStateful();
        }

        @Override
        public void setTintList(ColorStateList list) {
            tint = list;
            invalidateSelf();
        }

        @Override
        public void setAlpha(int value) {
            alpha = value;
            invalidateSelf();
        }

        @Override
        public int getAlpha() {
            return alpha;
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
