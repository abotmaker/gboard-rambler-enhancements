package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.widget.FrameLayout;
import android.widget.ImageView;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "en-rUS")
public class RamblerMicIconTest {
    private Context context;
    private String savedField;
    private FrameLayout key;
    private ImageView icon;
    private final Drawable stock = new ColorDrawable(0xFF3366CC);

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        savedField = RamblerDynamicConfig.MIC_KEY_FLAGS_FIELD;
        RamblerDynamicConfig.MIC_KEY_FLAGS_FIELD = "h";
        key = new FrameLayout(context);
        icon = new ImageView(context);
        icon.setImageDrawable(stock);
        key.addView(icon);
    }

    @After
    public void tearDown() {
        RamblerDynamicConfig.MIC_KEY_FLAGS_FIELD = savedField;
        RamblerEnhancementsSettings.preferencesOrNull(context).edit().clear().commit();
    }

    private void choose(String engine) {
        RamblerEnhancementsSettings.writeVoiceEngine(context, engine);
    }

    private String shown() {
        return icon.getDrawable() instanceof RamblerMicIcon.MicDrawable mic ? mic.engine : "stock";
    }

    @Test
    public void eachEngineHasItsOwnIconAndRamblerKeepsGboards() {
        FakeVoiceButton button = new FakeVoiceButton(0x40);
        RamblerMicIcon.onMicShown(key, button);
        assertSame(stock, icon.getDrawable());
        assertNull(key.getStateDescription());

        choose("auto");
        RamblerMicIcon.refresh(context);
        assertEquals("auto", shown());
        assertEquals("Automatic", key.getStateDescription().toString());

        choose("local");
        RamblerMicIcon.refresh(context);
        assertEquals("local", shown());
        assertEquals("On this phone", key.getStateDescription().toString());

        choose("rambler");
        RamblerMicIcon.refresh(context);
        assertSame(stock, icon.getDrawable());
        assertNull(key.getStateDescription());
    }

    @Test
    public void plainVoiceTypingKeepsItsIcon() {
        choose("local");
        for (int flags : new int[] {1, 2, 4, 16, 32}) {
            RamblerMicIcon.onMicShown(key, new FakeVoiceButton(flags));
            assertSame(stock, icon.getDrawable());
        }
    }

    /** Another keyboard language can turn the same button into plain voice typing. */
    @Test
    public void aButtonThatStopsStartingRamblerIsGivenBack() {
        choose("local");
        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(0x40));
        assertEquals("local", shown());
        assertEquals("On this phone", String.valueOf(key.getStateDescription()));
        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(2));
        assertSame(stock, icon.getDrawable());
        assertNull(key.getStateDescription());
    }

    @Test
    public void anUnknownGboardChangesNothing() {
        choose("local");
        RamblerDynamicConfig.MIC_KEY_FLAGS_FIELD = "";
        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(0x40));
        RamblerDynamicConfig.MIC_KEY_FLAGS_FIELD = "renamed";
        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(0x40));
        RamblerMicIcon.onMicShown(null, null);
        assertSame(stock, icon.getDrawable());
    }

    @Test
    public void anIconGboardReplacedIsLeftAlone() {
        choose("auto");
        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(0x40));
        Drawable other = new ColorDrawable(0xFF00FF00);
        icon.setImageDrawable(other);
        choose("local");
        RamblerMicIcon.refresh(context);
        assertSame(other, icon.getDrawable());

        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(0x40));
        assertEquals("local", shown());
        choose("rambler");
        RamblerMicIcon.refresh(context);
        assertSame(other, icon.getDrawable());
    }

    @Test
    public void iconsDifferAndTakeGboardsColour() {
        choose("local");
        RamblerMicIcon.onMicShown(key, new FakeVoiceButton(0x40));
        assertEquals(0xFF3366CC, draw(icon.getDrawable()).getPixel(42, 36));

        Bitmap cloud = draw(RamblerMicIcon.forSettings(context, "rambler", 0xFFFFFFFF));
        Bitmap auto = draw(RamblerMicIcon.forSettings(context, "auto", 0xFFFFFFFF));
        Bitmap local = draw(RamblerMicIcon.forSettings(context, "local", 0xFFFFFFFF));
        assertFalse(cloud.sameAs(auto));
        assertFalse(cloud.sameAs(local));
        assertFalse(auto.sameAs(local));

        Drawable tinted = RamblerMicIcon.forSettings(context, "auto", 0xFFFFFFFF);
        tinted.setTintList(ColorStateList.valueOf(0xFFFF0000));
        assertEquals(0xFFFF0000, draw(tinted).getPixel(42, 36));
        assertTrue(tinted.getIntrinsicWidth() > 0);
        assertNotSame(stock, tinted);
    }

    /** At 96 px the middle of the mic is at (44, 36). */
    private static Bitmap draw(Drawable drawable) {
        Bitmap bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, 96, 96);
        drawable.draw(new Canvas(bitmap));
        return bitmap;
    }

    private static final class FakeVoiceButton {
        @SuppressWarnings("unused")
        private final int h;

        FakeVoiceButton(int flags) {
            h = flags;
        }
    }
}
