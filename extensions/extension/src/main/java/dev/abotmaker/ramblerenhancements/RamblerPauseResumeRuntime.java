package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Experimental Hybrid B Pause &amp; Resume dictation runtime.
 *
 * <p>Normal dictations (when the user never taps Pause) remain 100% stock Gboard. On the first
 * tap on Pause, Segment 1's raw 16 kHz mono 16-bit PCM is copied from Gboard's {@code AudioCache}
 * ({@code fjh.f(sme.b)}), the live S3 stream is aborted cleanly so the microphone turns off, and
 * subsequent resumed segments are recorded locally via {@link AudioRecord}. On Finish ({@code ✓}),
 * all PCM segments are encoded once with Gboard's built-in {@code OggOpusEncoder} and submitted
 * once through {@code SingleRecognizerRetryPlan} ({@code retryBatchRecognition}).</p>
 */
final class RamblerPauseResumeRuntime {
    private static final String TAG = "RamblerEnhancements";
    static final int SAMPLE_RATE_HZ = 16000;
    static final int BYTES_PER_SAMPLE = 2; // 16-bit mono
    static final int BYTES_PER_SECOND = SAMPLE_RATE_HZ * BYTES_PER_SAMPLE;
    static final int MAX_TOTAL_PCM_BYTES = BYTES_PER_SECOND * 600; // 10 min safety cap (~19.2 MB)
    static final int ENCODE_CHUNK_BYTES = 3200; // 100 ms chunks

    enum State {
        IDLE,
        PAUSED,
        RECORDING_LOCAL,
        SUBMITTING
    }

    interface Listener {
        void onStateChanged(State state, long elapsedSpeakingMs, String errorMessage);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "rambler-pause-resume");
        t.setDaemon(true);
        return t;
    });

    private static final Object LOCK = new Object();
    private static final List<byte[]> SEGMENTS = new ArrayList<byte[]>();
    private static volatile State state = State.IDLE;
    private static volatile long accumulatedMs;
    private static volatile long localSegmentStartMs;
    private static volatile AudioRecord activeRecorder;
    private static volatile AtomicBoolean recordingFlag;
    private static volatile Thread recordingThread;
    private static volatile Object pausedAgentic;
    private static volatile Listener listener;

    private static final Runnable TICK_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            State s = state;
            if (s == State.RECORDING_LOCAL || s == State.PAUSED) {
                notifyListener(s, currentElapsedSpeakingMs(), null);
                if (s == State.RECORDING_LOCAL) {
                    MAIN.postDelayed(this, 250L);
                }
            }
        }
    };

    private RamblerPauseResumeRuntime() {
    }

    static State getState() {
        return state;
    }

    static boolean isSessionActive() {
        State s = state;
        return s == State.PAUSED || s == State.RECORDING_LOCAL || s == State.SUBMITTING;
    }

    static void setListener(Listener l) {
        listener = l;
    }

    static long currentElapsedSpeakingMs() {
        long base = accumulatedMs;
        if (state == State.RECORDING_LOCAL && localSegmentStartMs > 0L) {
            base += Math.max(0L, SystemClock.elapsedRealtime() - localSegmentStartMs);
        }
        return base;
    }

    static String formatDuration(long millis) {
        long totalSec = Math.max(0L, millis / 1000L);
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return String.format("%02d:%02d", Long.valueOf(min), Long.valueOf(sec));
    }

    /**
     * Captures Segment 1's raw PCM from Gboard's active {@code AudioCache}, aborts the live S3
     * session so the mic turns off, and transitions into {@link State#PAUSED}.
     *
     * @return {@code true} if pause succeeded and the Paused bar should be shown.
     */
    static boolean pauseFromLiveSession(Context context) {
        if (!RamblerDynamicConfig.FEATURE_PAUSE_RESUME) {
            logInfo("pause skipped: FEATURE_PAUSE_RESUME=false");
            toast(context, RamblerText.get(context, R.string.rambler_pause_toast_unavailable));
            return false;
        }
        Object agentic = RamblerSpacebarTrigger.activeAgenticOrNull();
        if (agentic == null) {
            logInfo("pause skipped: activeAgentic is null");
            toast(context, RamblerText.get(context, R.string.rambler_pause_toast_unavailable));
            return false;
        }
        byte[] seg1 = readCachedPcm(agentic);
        if (seg1 == null || seg1.length == 0) {
            logInfo("pause skipped: cached PCM is empty/null");
            toast(context, RamblerText.get(context, R.string.rambler_pause_toast_no_audio));
            return false;
        }
        synchronized (LOCK) {
            SEGMENTS.clear();
            SEGMENTS.add(seg1);
            accumulatedMs = (seg1.length * 1000L) / BYTES_PER_SECOND;
            localSegmentStartMs = 0L;
            pausedAgentic = agentic;
            state = State.PAUSED;
        }
        logInfo("paused seg1: pcmBytes=" + seg1.length + " approxMs=" + accumulatedMs);

        // Stop the active S3 stream cleanly so the mic releases.
        boolean aborted = RamblerSpacebarTrigger.abortActiveAgentic();
        logInfo("aborted live session=" + aborted);

        MAIN.removeCallbacks(TICK_RUNNABLE);
        notifyListener(State.PAUSED, accumulatedMs, null);
        return true;
    }

    /** Starts recording a local 16 kHz mono 16-bit PCM segment via {@link AudioRecord}. */
    static boolean resumeLocalRecording(final Context context) {
        if (state != State.PAUSED) {
            return false;
        }
        int totalBytes = totalBufferedBytes();
        if (totalBytes >= MAX_TOTAL_PCM_BYTES) {
            logInfo("resume blocked: max PCM buffer reached bytes=" + totalBytes);
            toast(context, RamblerText.get(context, R.string.rambler_pause_toast_limit));
            return false;
        }
        int minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) {
            minBuf = ENCODE_CHUNK_BYTES * 2;
        }
        final int bufSize = Math.max(minBuf * 2, ENCODE_CHUNK_BYTES * 2);
        final AudioRecord recorder;
        try {
            recorder = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize);
            if (recorder.getState() != AudioRecord.STATE_INITIALIZED) {
                recorder.release();
                logInfo("resume failed: AudioRecord not initialized");
                toast(context, RamblerText.get(context, R.string.rambler_pause_toast_mic_err));
                return false;
            }
            recorder.startRecording();
        } catch (Throwable err) {
            logInfo("resume failed: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            toast(context, RamblerText.get(context, R.string.rambler_pause_toast_mic_err));
            return false;
        }

        final AtomicBoolean keepRecording = new AtomicBoolean(true);
        final int remainingCap = Math.max(0, MAX_TOTAL_PCM_BYTES - totalBytes);
        final ByteArrayOutputStream segOut = new ByteArrayOutputStream(Math.min(bufSize * 8, 65536));
        activeRecorder = recorder;
        recordingFlag = keepRecording;
        localSegmentStartMs = SystemClock.elapsedRealtime();
        state = State.RECORDING_LOCAL;
        logInfo("resumed local recording bufSize=" + bufSize + " remainingCap=" + remainingCap);

        Thread t = new Thread(() -> {
            byte[] buf = new byte[ENCODE_CHUNK_BYTES];
            try {
                while (keepRecording.get()) {
                    int read = recorder.read(buf, 0, buf.length);
                    if (read > 0) {
                        int allow = Math.min(read, remainingCap - segOut.size());
                        if (allow > 0) {
                            segOut.write(buf, 0, allow);
                        }
                        if (segOut.size() >= remainingCap) {
                            keepRecording.set(false);
                            MAIN.post(() -> pauseLocalRecording(context));
                            break;
                        }
                    } else if (read < 0) {
                        logInfo("AudioRecord read error=" + read);
                        break;
                    }
                }
            } catch (Throwable err) {
                logInfo("local capture error: " + err.getMessage());
            } finally {
                try {
                    recorder.stop();
                } catch (Throwable ignored) {
                }
                try {
                    recorder.release();
                } catch (Throwable ignored) {
                }
                byte[] captured = segOut.toByteArray();
                synchronized (LOCK) {
                    if (captured.length > 0) {
                        SEGMENTS.add(captured);
                    }
                    if (localSegmentStartMs > 0L) {
                        accumulatedMs += Math.max(0L, SystemClock.elapsedRealtime() - localSegmentStartMs);
                        localSegmentStartMs = 0L;
                    }
                    if (activeRecorder == recorder) {
                        activeRecorder = null;
                    }
                }
                logInfo("local segment ended bytes=" + captured.length
                        + " totalSegments=" + segmentCount()
                        + " totalBytes=" + totalBufferedBytes());
            }
        }, "rambler-pause-mic");
        t.setDaemon(true);
        recordingThread = t;
        t.start();

        MAIN.removeCallbacks(TICK_RUNNABLE);
        MAIN.postDelayed(TICK_RUNNABLE, 250L);
        notifyListener(State.RECORDING_LOCAL, currentElapsedSpeakingMs(), null);
        return true;
    }

    /** Stops an active local {@link AudioRecord} segment and returns to {@link State#PAUSED}. */
    static void pauseLocalRecording(Context context) {
        MAIN.removeCallbacks(TICK_RUNNABLE);
        stopLocalRecorderBlocking();
        if (state == State.RECORDING_LOCAL) {
            state = State.PAUSED;
        }
        long elapsed = accumulatedMs;
        logInfo("paused local: totalSegments=" + segmentCount()
                + " totalBytes=" + totalBufferedBytes()
                + " elapsedMs=" + elapsed);
        notifyListener(state, elapsed, null);
    }

    /** Stops any active recording, encodes combined PCM to OggOpus, and submits to Gboard. */
    static void finishAndSubmit(final Context context) {
        MAIN.removeCallbacks(TICK_RUNNABLE);
        final Context appCtx = context != null && context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        final Object agentic;
        synchronized (LOCK) {
            agentic = pausedAgentic != null
                    ? pausedAgentic
                    : RamblerSpacebarTrigger.activeAgenticOrNull();
            state = State.SUBMITTING;
        }
        notifyListener(State.SUBMITTING, currentElapsedSpeakingMs(), null);

        WORKER.execute(() -> {
            stopLocalRecorderBlocking();
            byte[] combinedPcm;
            int segCount;
            synchronized (LOCK) {
                segCount = SEGMENTS.size();
                combinedPcm = concatenateSegments(SEGMENTS);
                SEGMENTS.clear();
            }
            if (combinedPcm.length == 0) {
                logInfo("submit skipped: empty combined PCM");
                resetToIdle(null);
                toast(appCtx, RamblerText.get(appCtx, R.string.rambler_pause_toast_no_audio));
                return;
            }
            long t0 = SystemClock.elapsedRealtime();
            byte[] oggBytes;
            try {
                oggBytes = encodeOggOpus(appCtx, combinedPcm);
            } catch (Throwable err) {
                logInfo("encode FAILED: " + err.getClass().getSimpleName() + ": " + err.getMessage());
                resetToIdle(err.getMessage());
                toast(appCtx, RamblerText.get(appCtx, R.string.rambler_pause_toast_submit_err));
                return;
            }
            long encodeMs = SystemClock.elapsedRealtime() - t0;
            logInfo("encoded: segments=" + segCount
                    + " pcmBytes=" + combinedPcm.length
                    + " oggBytes=" + (oggBytes == null ? 0 : oggBytes.length)
                    + " encodeMs=" + encodeMs);

            if (oggBytes == null || oggBytes.length == 0) {
                resetToIdle("Empty OggOpus output");
                toast(appCtx, RamblerText.get(appCtx, R.string.rambler_pause_toast_submit_err));
                return;
            }

            boolean ok = submitBatchOggOpus(agentic, oggBytes);
            logInfo("submitBatchOggOpus ok=" + ok + " oggBytes=" + oggBytes.length);
            if (!ok) {
                toast(appCtx, RamblerText.get(appCtx, R.string.rambler_pause_toast_submit_err));
            }
            resetToIdle(ok ? null : "submit failed");
        });
    }

    /** Discards all paused/recorded segments and returns to {@link State#IDLE}. */
    static void cancelAndDiscard() {
        MAIN.removeCallbacks(TICK_RUNNABLE);
        stopLocalRecorderBlocking();
        synchronized (LOCK) {
            SEGMENTS.clear();
            accumulatedMs = 0L;
            localSegmentStartMs = 0L;
            pausedAgentic = null;
            state = State.IDLE;
        }
        logInfo("cancelled and discarded all segments");
        notifyListener(State.IDLE, 0L, null);
    }

    private static void resetToIdle(String err) {
        synchronized (LOCK) {
            SEGMENTS.clear();
            accumulatedMs = 0L;
            localSegmentStartMs = 0L;
            pausedAgentic = null;
            state = State.IDLE;
        }
        notifyListener(State.IDLE, 0L, err);
    }

    private static void stopLocalRecorderBlocking() {
        AtomicBoolean flag = recordingFlag;
        recordingFlag = null;
        if (flag != null) {
            flag.set(false);
        }
        Thread t = recordingThread;
        recordingThread = null;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(1000L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        AudioRecord r = activeRecorder;
        activeRecorder = null;
        if (r != null) {
            try {
                r.stop();
            } catch (Throwable ignored) {
            }
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    static byte[] concatenateSegments(List<byte[]> segments) {
        if (segments == null || segments.isEmpty()) {
            return new byte[0];
        }
        int total = 0;
        for (byte[] s : segments) {
            if (s != null) {
                total += s.length;
            }
        }
        if (total == 0) {
            return new byte[0];
        }
        byte[] out = new byte[total];
        int pos = 0;
        for (byte[] s : segments) {
            if (s != null && s.length > 0) {
                System.arraycopy(s, 0, out, pos, s.length);
                pos += s.length;
            }
        }
        return out;
    }

    private static int totalBufferedBytes() {
        synchronized (LOCK) {
            int total = 0;
            for (byte[] s : SEGMENTS) {
                total += s.length;
            }
            return total;
        }
    }

    private static int segmentCount() {
        synchronized (LOCK) {
            return SEGMENTS.size();
        }
    }

    private static byte[] readCachedPcm(Object agentic) {
        try {
            ClassLoader cl = agentic.getClass().getClassLoader();
            Field handlerField = findField(agentic.getClass(), RamblerDynamicConfig.PAUSE_AGENTIC_HANDLER_FIELD);
            if (handlerField == null) {
                logInfo("readCachedPcm: missing handlerField=" + RamblerDynamicConfig.PAUSE_AGENTIC_HANDLER_FIELD);
                return null;
            }
            Object handler = handlerField.get(agentic);
            if (handler == null) {
                logInfo("readCachedPcm: handler instance is null");
                return null;
            }
            Class<?> pcmEnumClass = Class.forName(RamblerDynamicConfig.PAUSE_PCM_ENUM_CLASS, false, cl);
            Field pcmField = pcmEnumClass.getDeclaredField(RamblerDynamicConfig.PAUSE_PCM_ENUM_FIELD);
            pcmField.setAccessible(true);
            Object pcmEnumVal = pcmField.get(null);
            Method getData = handler.getClass().getDeclaredMethod(
                    RamblerDynamicConfig.PAUSE_HANDLER_GET_DATA_METHOD, pcmEnumClass);
            getData.setAccessible(true);
            Object res = getData.invoke(handler, pcmEnumVal);
            return res instanceof byte[] ? (byte[]) res : null;
        } catch (Throwable err) {
            logInfo("readCachedPcm error: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            return null;
        }
    }

    private static byte[] encodeOggOpus(Context context, byte[] pcm) throws Exception {
        ClassLoader cl = context.getClassLoader();
        Class<?> factoryCls = Class.forName(RamblerDynamicConfig.PAUSE_OPUS_FACTORY_CLASS, true, cl);
        Method create = factoryCls.getDeclaredMethod(
                RamblerDynamicConfig.PAUSE_OPUS_FACTORY_METHOD, Context.class, int.class);
        create.setAccessible(true);
        Object encoder = create.invoke(null, context, Integer.valueOf(1));
        if (encoder == null) {
            throw new IllegalStateException("OggOpusEncoder factory returned null");
        }
        Class<?> encoderCls = encoder.getClass();
        Method process = encoderCls.getDeclaredMethod(
                RamblerDynamicConfig.PAUSE_OPUS_PROCESS_METHOD, byte[].class, int.class, int.class);
        process.setAccessible(true);
        Method flush = encoderCls.getDeclaredMethod(RamblerDynamicConfig.PAUSE_OPUS_FLUSH_METHOD);
        flush.setAccessible(true);

        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, pcm.length / 8));
        try {
            int offset = 0;
            while (offset < pcm.length) {
                int len = Math.min(ENCODE_CHUNK_BYTES, pcm.length - offset);
                Object chunk = process.invoke(encoder, pcm, Integer.valueOf(offset), Integer.valueOf(len));
                if (chunk instanceof byte[] b && b.length > 0) {
                    out.write(b);
                }
                offset += len;
            }
        } finally {
            Object tail = flush.invoke(encoder);
            if (tail instanceof byte[] b && b.length > 0) {
                out.write(b);
            }
        }
        return out.toByteArray();
    }

    private static boolean submitBatchOggOpus(Object agentic, byte[] oggBytes) {
        if (agentic == null) {
            logInfo("submitBatchOggOpus: agentic is null");
            return false;
        }
        try {
            ClassLoader cl = agentic.getClass().getClassLoader();
            Field handlerField = findField(agentic.getClass(), RamblerDynamicConfig.PAUSE_AGENTIC_HANDLER_FIELD);
            Field uiField = findField(agentic.getClass(), RamblerDynamicConfig.SPACEBAR_LP_AGENTIC_UI_MANAGER_FIELD);
            if (handlerField == null || uiField == null) {
                logInfo("submitBatchOggOpus: missing handler/ui field");
                return false;
            }
            Object handler = handlerField.get(agentic);
            Object uiManager = uiField.get(agentic);
            if (handler == null || uiManager == null) {
                logInfo("submitBatchOggOpus: handler or uiManager is null (h="
                        + (handler != null) + ", ui=" + (uiManager != null) + ")");
                return false;
            }

            // Ensure krm (VoiceInputHandler) is initialized inside fjh.
            Field innerField = findField(handler.getClass(), RamblerDynamicConfig.PAUSE_HANDLER_INNER_FIELD);
            if (innerField != null && innerField.get(handler) == null) {
                Method initMethod = handler.getClass().getDeclaredMethod(
                        RamblerDynamicConfig.PAUSE_HANDLER_INIT_METHOD);
                initMethod.setAccessible(true);
                initMethod.invoke(handler);
                logInfo("submitBatchOggOpus: re-initialized inner VoiceInputHandler");
            }

            Class<?> retryTypeCls = Class.forName(RamblerDynamicConfig.PAUSE_RETRY_TYPE_ENUM_CLASS, false, cl);
            Field retryTypeField = retryTypeCls.getDeclaredField(RamblerDynamicConfig.PAUSE_RETRY_TYPE_ENUM_FIELD);
            retryTypeField.setAccessible(true);
            Object serverRetryType = retryTypeField.get(null);

            Class<?> errEnumCls = Class.forName(RamblerDynamicConfig.PAUSE_ERROR_ENUM_CLASS, false, cl);
            Field noneField = errEnumCls.getDeclaredField(RamblerDynamicConfig.PAUSE_ERROR_ENUM_FIELD);
            noneField.setAccessible(true);
            Object noneError = noneField.get(null);

            Class<?> planCls = Class.forName(RamblerDynamicConfig.PAUSE_RETRY_PLAN_CLASS, false, cl);
            Constructor<?> ctor = planCls.getDeclaredConstructor(
                    agentic.getClass(), byte[].class, retryTypeCls, errEnumCls, int.class);
            ctor.setAccessible(true);
            Object plan = ctor.newInstance(
                    agentic, oggBytes, serverRetryType, noneError, Integer.valueOf(0));

            Method exec = planCls.getDeclaredMethod(
                    RamblerDynamicConfig.PAUSE_RETRY_PLAN_EXEC_METHOD,
                    handlerField.getType(),
                    uiField.getType());
            exec.setAccessible(true);

            MAIN.post(() -> {
                try {
                    exec.invoke(plan, handler, uiManager);
                    logInfo("SingleRecognizerRetryPlan.execute invoked on main thread");
                } catch (Throwable err) {
                    logInfo("SingleRecognizerRetryPlan.execute failed: "
                            + err.getClass().getSimpleName() + ": " + err.getMessage());
                }
            });
            return true;
        } catch (Throwable err) {
            logInfo("submitBatchOggOpus error: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            return false;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        if (cls == null || name == null || name.isEmpty()) {
            return null;
        }
        Class<?> cur = cls;
        while (cur != null && cur != Object.class) {
            try {
                Field f = cur.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                cur = cur.getSuperclass();
            }
        }
        return null;
    }

    private static void notifyListener(State s, long elapsedMs, String err) {
        Listener l = listener;
        if (l == null) {
            return;
        }
        MAIN.post(() -> l.onStateChanged(s, elapsedMs, err));
    }

    private static void toast(Context context, String msg) {
        if (context == null || msg == null || msg.isEmpty()) {
            return;
        }
        Context app = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        MAIN.post(() -> {
            try {
                Toast.makeText(app, msg, Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        });
    }

    private static void logInfo(String msg) {
        try {
            Log.i(TAG, "PauseResume: " + msg);
        } catch (Throwable ignored) {
        }
    }
}
