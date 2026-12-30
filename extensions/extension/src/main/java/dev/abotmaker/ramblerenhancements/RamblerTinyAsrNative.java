package dev.abotmaker.ramblerenhancements;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * JNI bridge for Telegram's TinyASR native library ({@code libtinyasr_jni.so}).
 *
 * <p>The native library is loaded lazily on first use so idle Gboard sessions carry zero native
 * memory overhead when local voice typing is unused.</p>
 */
public final class RamblerTinyAsrNative {
    private static final String LIB_NAME = "tinyasr_jni";

    private static final Object LOAD_LOCK = new Object();
    private static volatile boolean loadAttempted;
    private static volatile boolean libraryLoaded;
    private static volatile String loadError;

    private RamblerTinyAsrNative() {
    }

    public static boolean ensureLoaded() {
        if (loadAttempted) {
            return libraryLoaded;
        }
        synchronized (LOAD_LOCK) {
            if (loadAttempted) {
                return libraryLoaded;
            }
            try {
                System.loadLibrary(LIB_NAME);
                libraryLoaded = true;
                loadError = null;
            } catch (Throwable t) {
                libraryLoaded = false;
                loadError = t.getClass().getSimpleName() + ": " + t.getMessage();
            } finally {
                loadAttempted = true;
            }
            return libraryLoaded;
        }
    }

    public static boolean isLoaded() {
        return libraryLoaded;
    }

    public static String getLoadError() {
        return loadError;
    }

    public static native int nativeVersion();

    public static native int nativePinToBigCores();

    public static native long nativeLoadModels(String asrPath, String vadPath, String[] errOut);

    public static native void nativeFreeModels(long modelsHandle);

    public static native void nativeSetThreads(long modelsHandle, int threads);

    public static native String[] nativeModelLanguages(long modelsHandle);

    public static native long nativeSessionNew(
            long modelsHandle, String lang, int beam, boolean lowCpu, String[] errOut);

    public static native void nativeSessionSetContext(
            long sessionHandle, String title, String description, String caption, float score);

    public static native String nativeSessionPush(
            long sessionHandle, float[] pcm, int offset, int length);

    public static native String nativeSessionFinish(long sessionHandle);

    public static native void nativeSessionFree(long sessionHandle);

    /**
     * Parses TinyASR JSON event arrays ({@code commit}, {@code replace}, {@code partial}) and
     * updates {@code committedOut}. Returns the latest partial string if a {@code partial} event
     * was present, an empty string if a {@code commit}/{@code replace} cleared the open partial,
     * or {@code null} when no text event was present.
     */
    static String extractEvents(String eventsJson, StringBuilder committedOut) {
        if (eventsJson == null || eventsJson.isEmpty()) {
            return null;
        }
        String latestPartial = null;
        try {
            JSONArray arr = new JSONArray(eventsJson);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject ev = arr.optJSONObject(i);
                if (ev == null) {
                    continue;
                }
                String type = ev.optString("type", "");
                if ("commit".equals(type)) {
                    appendWords(ev.optJSONArray("words"), committedOut);
                    latestPartial = "";
                } else if ("replace".equals(type)) {
                    committedOut.setLength(0);
                    appendWords(ev.optJSONArray("words"), committedOut);
                    latestPartial = "";
                } else if ("partial".equals(type)) {
                    StringBuilder p = new StringBuilder();
                    appendWords(ev.optJSONArray("open"), p);
                    appendWords(ev.optJSONArray("tail"), p);
                    latestPartial = p.toString().trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return latestPartial;
    }

    private static void appendWords(JSONArray words, StringBuilder out) {
        if (words == null) {
            return;
        }
        for (int i = 0; i < words.length(); i++) {
            JSONObject w = words.optJSONObject(i);
            if (w == null) {
                continue;
            }
            String text = w.optString("text", "");
            if (text.isEmpty()) {
                continue;
            }
            boolean join = w.optBoolean("join", false);
            if (!join && out.length() > 0) {
                char prev = out.charAt(out.length() - 1);
                if (prev != ' ' && prev != '\n') {
                    out.append(' ');
                }
            }
            out.append(text);
        }
    }
}
