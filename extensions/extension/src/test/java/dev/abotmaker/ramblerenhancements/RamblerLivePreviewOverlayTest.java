package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.graphics.Color;
import android.os.Looper;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowChoreographer;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.time.Duration;

/** Drives the real overlay above a stand-in keyboard toolbar. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w411dp-h900dp-night-xhdpi")
public class RamblerLivePreviewOverlayTest {
    private static final int FULL_PARTIAL_ALPHA = 0x99;

    @Before
    public void setUp() throws Exception {
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Activity activity = Robolectric.buildActivity(Activity.class).setup().visible().get();
        View toolbar = new View(activity);
        FrameLayout root = new FrameLayout(activity);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(822, 88, Gravity.BOTTOM);
        params.bottomMargin = 600;
        root.addView(toolbar, params);
        activity.setContentView(root);
        idle(100);
        setToolbar(new WeakReference<View>(toolbar));
    }

    @After
    public void tearDown() throws Exception {
        RamblerLivePreviewOverlay.hide();
        idle(400);
        setToolbar(null);
        ShadowChoreographer.reset();
    }

    @Test
    public void newestWordFadesInWhileYouTalk() throws Exception {
        showWords();
        assertTrue("still fading in", lastWordAlpha() < FULL_PARTIAL_ALPHA);
        idle(400);
        assertEquals(FULL_PARTIAL_ALPHA, lastWordAlpha());
    }

    @Test
    public void lastWordIsNotLeftFaintWhenYouLetGoWhileItFadesIn() throws Exception {
        showWords();
        assertTrue("still fading in", lastWordAlpha() < FULL_PARTIAL_ALPHA);
        RamblerLivePreviewOverlay.markProcessing();
        idle(400);
        assertEquals("move the call to Thursday", text().toString());
        assertEquals(FULL_PARTIAL_ALPHA, lastWordAlpha());
    }

    private static void showWords() {
        RamblerLivePreviewOverlay.showListening();
        idle(300);
        RamblerLivePreviewOverlay.update("", "move the call to");
        idle(400);
        RamblerLivePreviewOverlay.update("", "move the call to Thursday");
        idle(32);
    }

    private static int lastWordAlpha() throws Exception {
        Spanned text = (Spanned) text();
        int last = text.length() - 1;
        ForegroundColorSpan[] spans = text.getSpans(last, last + 1, ForegroundColorSpan.class);
        assertEquals(1, spans.length);
        return Color.alpha(spans[0].getForegroundColor());
    }

    private static CharSequence text() throws Exception {
        Field field = RamblerLivePreviewOverlay.class.getDeclaredField("textView");
        field.setAccessible(true);
        return ((TextView) field.get(null)).getText();
    }

    private static void setToolbar(WeakReference<View> ref) throws Exception {
        Field field = RamblerPostDictationUndoChip.class.getDeclaredField("headerViewRef");
        field.setAccessible(true);
        field.set(null, ref);
    }

    private static void idle(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }
}
