package dev.abotmaker.ramblerenhancements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.view.inputmethod.EditorInfo;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public final class RamblerDebugReportTest {
    private static final String MARKER = "Zebrafish";
    private Context context;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        RamblerLog.clearForTesting();
        // Bind to this test's app before another test's cached context can claim the file.
        RamblerLog.snapshot(context);
        RamblerLog.clear(context);
    }

    @After
    public void tearDown() {
        RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS = false;
        RamblerDictationStats.clearForTesting();
        RamblerLog.clearForTesting();
    }

    @Test
    public void exceptionMessagesNeverReachTheLog() {
        Throwable error = new IllegalStateException(
                "bad JSON near " + MARKER, new IOException("cause " + MARKER));
        RamblerLog.w("RamblerEnhancements", "Failed to parse history JSON", error);

        String report = RamblerDebugReport.build(context);
        assertTrue(report.contains("Failed to parse history JSON"));
        assertTrue(report.contains("java.lang.IllegalStateException"));
        assertTrue(report.contains("java.io.IOException"));
        assertFalse(report.contains(MARKER));
    }

    @Test
    public void abortNamesTheCodeThatCausedIt() {
        RamblerDictationStats.onVoiceAbort();
        assertTrue(RamblerDebugReport.build(context)
                .contains("from=RamblerDebugReportTest.abortNamesTheCodeThatCausedIt"));
        assertEquals("fiu.y<ffl.run", RamblerLog.callers(new StackTraceElement[] {
                new StackTraceElement("dev.abotmaker.Hook", "onVoiceAbort", null, 1),
                new StackTraceElement("fiu", "y", null, 1),
                new StackTraceElement("ffl", "run", null, 1),
                new StackTraceElement("android.os.Handler", "dispatchMessage", null, 1),
                new StackTraceElement("java.lang.reflect.Method", "invoke", null, 1)}));
    }

    @Test
    public void byokErrorsKeepOnlyTheirCategory() {
        assertEquals("HTTP 429", RamblerLog.errorKind("HTTP 429: quota for " + MARKER));
        assertEquals("SocketTimeoutException",
                RamblerLog.errorKind("SocketTimeoutException: " + MARKER));
        assertEquals("unknown", RamblerLog.errorKind(null));
    }

    @Test
    public void credentialsAndAddressesAreScrubbed() {
        String line = RamblerLog.scrub(
                "key sk-test-secret123 at https://my.host/v1 mail a@b.co Bearer abc.def");
        assertEquals("key [key] at [url] mail [email] [key]", line);
    }

    @Test
    public void dictatedTextAndSavedContentStayOutOfTheReport() {
        RamblerDynamicConfig.FEATURE_PRODUCTIVITY_TOOLS = true;
        context.getSharedPreferences(RamblerEnhancementsSettings.PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(RamblerEnhancementsSettings.PREF_KEY_HISTORY_ENABLED, true)
                .putString(RamblerEnhancementsSettings.PREF_KEY_VOICE_SEND_TRIGGERS, MARKER)
                .putString(RamblerTextPipeline.PREF_KEY_SNIPPETS_JSON,
                        "[{\"trigger\":\"" + MARKER + "\",\"replacement\":\"" + MARKER + "\"}]")
                .putString(RamblerWritingToolsByokClient.PREF_KEY_BYOK_BASE_URL,
                        "https://" + MARKER + ".example/v1")
                .putString(RamblerWritingToolsByokClient.PREF_KEY_BYOK_MODEL, MARKER + " private")
                .commit();
        RamblerTextPipeline.recordHistory(context, "com.example.app", MARKER, 1L);
        EditorInfo editor = new EditorInfo();
        editor.packageName = "com.example.app";
        RamblerTextPipeline.transformText(context, MARKER, editor, editor.packageName);
        RamblerLog.i("Dictation", "commit: in=9 out=9 pkg=com.example.app");

        String report = RamblerDebugReport.build(context);
        assertFalse(report, report.contains(MARKER));
        assertTrue(report.contains("## Setup"));
        assertTrue(report.contains("## Settings"));
        assertTrue(report.contains("history: on"));
        assertTrue(report.contains(" server=custom "));
        assertTrue(report.contains("com.example.app"));
    }

    @Test
    public void saysWhereDictationRuns() {
        boolean before = RamblerDynamicConfig.FEATURE_LOCAL_TINYASR;
        try {
            RamblerDynamicConfig.FEATURE_LOCAL_TINYASR = true;
            RamblerEnhancementsSettings.writeVoiceEngine(
                    context, RamblerEnhancementsSettings.VOICE_ENGINE_AUTO);
            String report = RamblerDebugReport.build(context);
            assertTrue(report, report.contains("\nonline or offline: auto\n"));
            assertTrue(report, report.contains("\noffline languages downloaded: none\n"));
            assertTrue(report, report.contains("\noffline spoken language: "));
            assertTrue(report, report.contains("\noffline paragraphs: on\n"));
            assertTrue(report, report.contains("\nswipe mic to switch: on\n"));
            assertTrue(report, report.contains("\nswap mic and menu: off\n"));
            assertTrue(report, report.matches("(?s).*\ninternet now: (yes|no), VPN off\n.*"));
            assertTrue(report, report.contains("\nmic icon hook: "));
            assertTrue(report, report.contains("\nmicrophone permission: no\n"));
            assertTrue(report, report.contains("\nBluetooth mic: setting=unknown, connected="));
            assertTrue(report, report.contains("\nscreen reader: off\n"));
            assertTrue(report, report.contains("\nkeyboard language: "));

            // A dictation that never started leaves its reason behind.
            RamblerEnhancementsSettings.writeVoiceEngine(
                    context, RamblerEnhancementsSettings.VOICE_ENGINE_LOCAL);
            RamblerTinyAsrRuntime.toggle(context);
            assertTrue(RamblerDebugReport.build(context)
                    .contains("not started, language not downloaded: keyboard="));

            RamblerDynamicConfig.FEATURE_LOCAL_TINYASR = false;
            assertFalse(RamblerDebugReport.build(context).contains("online or offline"));
        } finally {
            RamblerDynamicConfig.FEATURE_LOCAL_TINYASR = before;
        }
    }

    @Test
    public void bufferIsBoundedAndSurvivesAProcessRestart() {
        for (int i = 0; i < RamblerLog.MAX_ENTRIES + 25; i++) {
            RamblerLog.i("RamblerEnhancements", "event " + i);
        }
        List<String> entries = RamblerLog.snapshot(context);
        assertEquals(RamblerLog.MAX_ENTRIES, entries.size());
        assertTrue(entries.get(0).endsWith("event 25"));
        RamblerLog.flushNow();
        File file = new File(context.createDeviceProtectedStorageContext().getFilesDir(),
                RamblerLog.FILE_NAME);
        assertTrue(file.length() > 0);
    }

    private enum VoiceError {
        RECOGNITION_NETWORK_ERROR
    }

    @Test
    public void voiceErrorsSayWhy() {
        RamblerDictationStats.onVoiceStart();
        RamblerDictationStats.onVoiceErrorBegin(VoiceError.RECOGNITION_NETWORK_ERROR);
        RamblerDictationStats.onVoiceErrorPendingRetry();
        RamblerDictationStats.onVoiceErrorFinished();
        assertTrue(lastLogLine().endsWith(
                "error: waiting for auto retry, reason=RECOGNITION_NETWORK_ERROR"));

        RamblerDictationStats.onVoiceErrorBegin(VoiceError.RECOGNITION_NETWORK_ERROR);
        RamblerDictationStats.onVoiceErrorFinished();
        assertTrue(lastLogLine().endsWith(
                "session ended with an error, reason=RECOGNITION_NETWORK_ERROR"));

        // Anything but a fixed constant could hold the user's words, so it stays out of the log.
        RamblerDictationStats.onVoiceStart();
        RamblerDictationStats.onVoiceErrorBegin("my private words");
        RamblerDictationStats.onVoiceErrorFinished();
        assertTrue(lastLogLine().endsWith("session ended with an error, reason=unknown"));
    }

    private enum UiState {
        WAITING,
        LISTENING
    }

    @Test
    public void reportListsNewestEventsFirstAndCapsLength() {
        for (int i = 0; i < RamblerDebugReport.MAX_REPORT_EVENTS + 40; i++) {
            RamblerLog.i("RamblerEnhancements", "event-" + i);
        }
        String report = RamblerDebugReport.build(context);
        int totalEvents = RamblerLog.snapshot(context).size();
        int newest = RamblerDebugReport.MAX_REPORT_EVENTS + 39;
        assertTrue(report, report.contains(
                "## Recent events (" + RamblerDebugReport.MAX_REPORT_EVENTS
                        + " of " + totalEvents + ", newest first)\n"));
        int newestIdx = report.indexOf("event-" + newest);
        int prevIdx = report.indexOf("event-" + (newest - 1));
        assertTrue("newest event should appear first", newestIdx > 0 && prevIdx > newestIdx);
        assertFalse("oldest trimmed event should be omitted", report.contains("event-0\n"));

        // Long lines are also capped by character budget so pasted reports don't lose recent events.
        RamblerLog.clear(context);
        String padding = "x".repeat(220);
        for (int i = 0; i < 100; i++) {
            RamblerLog.i("RamblerEnhancements", "long-" + i + "-" + padding);
        }
        String capped = RamblerDebugReport.build(context);
        int eventsHeader = capped.indexOf("## Recent events (");
        assertTrue(eventsHeader > 0);
        assertTrue("events section should stay under char cap",
                capped.length() - eventsHeader <= RamblerDebugReport.MAX_REPORT_EVENT_CHARS + 128);
        assertTrue("newest long event must be kept", capped.contains("long-99-"));
        assertFalse("oldest long event should be trimmed by char cap", capped.contains("long-0-"));
    }

    @Test
    public void startAndListeningTimingsAreLogged() {
        final long[] now = {10_000L};
        RamblerDictationStats.setClockForTesting(new RamblerDictationStats.Clock() {
            @Override
            public long elapsedRealtime() {
                return now[0];
            }

            @Override
            public long currentTimeMillis() {
                return now[0];
            }
        });

        RamblerDictationStats.noteDictationTrigger();
        now[0] += 85L;
        RamblerDictationStats.onVoiceStart();
        assertTrue(lastLogLine(), lastLogLine().endsWith("Dictation: start: afterTapMs=85"));

        now[0] += 240L;
        RamblerCloseButton.update(null, null, 0, UiState.WAITING, null);
        RamblerCloseButton.update(null, null, 0, UiState.LISTENING, null);
        assertTrue(lastLogLine(), lastLogLine().endsWith("Dictation: listening: afterStartMs=240"));

        // Repeated LISTENING updates in the same session do not spam the log.
        int countAfterFirst = RamblerLog.snapshot(context).size();
        now[0] += 100L;
        RamblerCloseButton.update(null, null, 0, UiState.LISTENING, null);
        assertEquals(countAfterFirst, RamblerLog.snapshot(context).size());

        // A stale trigger (>30s old) is ignored rather than misattributed.
        RamblerDictationStats.noteDictationTrigger();
        now[0] += 35_000L;
        RamblerDictationStats.onVoiceStart();
        assertTrue(lastLogLine(), lastLogLine().endsWith("Dictation: start"));
    }

    private String lastLogLine() {
        List<String> entries = RamblerLog.snapshot(context);
        return entries.get(entries.size() - 1);
    }

    /** New code must log through RamblerLog, or it is missing from user reports. */
    @Test
    public void nothingLogsAroundRamblerLog() throws IOException {
        Path sources = new File("src/main/java").toPath();
        Pattern direct = Pattern.compile(
                "(?<![\\w.])Log\\.[vdiwe]\\(|android\\.util\\.Log\\b|printStackTrace\\(");
        try (Stream<Path> files = Files.walk(sources)) {
            List<String> offenders = files
                    .filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> !path.endsWith("RamblerLog.java"))
                    .filter(path -> {
                        try {
                            return direct.matcher(new String(
                                    Files.readAllBytes(path), StandardCharsets.UTF_8)).find();
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .map(path -> path.getFileName().toString())
                    .collect(Collectors.toList());
            assertTrue(offenders.toString(), offenders.isEmpty());
        }
    }
}
