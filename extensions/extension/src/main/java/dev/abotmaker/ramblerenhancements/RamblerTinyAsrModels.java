package dev.abotmaker.ramblerenhancements;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.LocaleList;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.inputmethod.InputMethodSubtype;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/**
 * Catalog, storage manager, and cancellable Hugging Face downloader for Telegram's
 * quantized INT4 TinyASR language packs ({@code .tzf}) and bundled Silero VAD
 * ({@code silero_vad.onnx}).
 *
 * <p>Models live strictly inside the app's private storage ({@code filesDir/tinyasr/}) and are
 * never bundled in the APK or Morphe patch bundle.</p>
 */
public final class RamblerTinyAsrModels {
    private static final String TAG = "RamblerTinyAsr";
    static final String BASE_DOWNLOAD_URL =
            "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/";
    static final String MODELS_DIR_NAME = "tinyasr";
    static final String VAD_FILE_NAME = "silero_vad.onnx";
    static final String VAD_REMOTE_NAME = "silero_vad.onnx.gz";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;

    public static final class ModelPack {
        public final String id;
        public final List<String> languages;
        public final int approxDownloadMb;
        private final String fileType;
        /** What the file starts with. */
        private final String header;

        ModelPack(String id, int approxDownloadMb, String... languages) {
            this(id, ".tzf", "TZF", approxDownloadMb, languages);
        }

        private ModelPack(
                String id, String fileType, String header, int approxDownloadMb,
                String... languages) {
            this.id = id;
            this.fileType = fileType;
            this.header = header;
            this.approxDownloadMb = approxDownloadMb;
            this.languages = Collections.unmodifiableList(Arrays.asList(languages));
        }

        public String localFileName() {
            return id + fileType;
        }

        public String remoteFileName() {
            return localFileName() + ".gz";
        }

        public String downloadUrl() {
            return BASE_DOWNLOAD_URL + remoteFileName();
        }

        public String findMatchingLanguageCode(String languageTag) {
            return matchLanguage(languages, languageTag);
        }
    }

    /** Which of {@code languages} a language tag such as "en-US" stands for, or null. */
    static String matchLanguage(List<String> languages, String languageTag) {
        if (languageTag == null || languageTag.trim().isEmpty()) {
            return null;
        }
        String norm = languageTag.trim().replace('_', '-').toLowerCase(Locale.ROOT);
        for (String code : languages) {
            if (code.equalsIgnoreCase(norm)) {
                return code;
            }
        }
        int dash = norm.indexOf('-');
        String base = dash > 0 ? norm.substring(0, dash) : norm;
        // Canonicalize legacy Android language codes.
        if ("iw".equals(base)) {
            base = "he";
        } else if ("in".equals(base)) {
            base = "id";
        } else if ("nb".equals(base) || "nn".equals(base)) {
            base = "no";
        }
        for (String code : languages) {
            int codeDash = code.indexOf('-');
            String codeBase = (codeDash > 0 ? code.substring(0, codeDash) : code)
                    .toLowerCase(Locale.ROOT);
            if (codeBase.equals(base)) {
                return code;
            }
        }
        return null;
    }

    public static final class ResolvedModel {
        public final ModelPack pack;
        public final File asrFile;
        public final File vadFile;
        public final String languageCode;

        public ResolvedModel(ModelPack pack, File asrFile, File vadFile, String languageCode) {
            this.pack = pack;
            this.asrFile = asrFile;
            this.vadFile = vadFile;
            this.languageCode = languageCode;
        }
    }

    enum DownloadError {
        NO_CONNECTION,
        NO_SPACE,
        OTHER
    }

    /** Called on the main thread. */
    public interface DownloadListener {
        /** @param startedOrEnded false if only the percentage moved on */
        void onDownloadChanged(ModelPack pack, boolean startedOrEnded);
    }

    static final int NOT_DOWNLOADING = -1;
    static final int WAITING = -2;
    private static final long MIN_FREE_BYTES = 20L * 1024L * 1024L;

    /** Tells which language is spoken, for the optional suggestion. Not a language to dictate in. */
    static final ModelPack LANGUAGE_CHECK = new ModelPack("tinylid", ".bin", "TLID", 4);
    /** More buttons don't fit next to each other. */
    static final int MAX_SPOKEN_LANGUAGES = 4;

    public static final List<ModelPack> CATALOG;

    static {
        List<ModelPack> list = new ArrayList<ModelPack>();
        list.add(new ModelPack("en-es-it-pt", 31, "en", "es", "it", "pt"));
        list.add(new ModelPack("en-ru-uk", 32, "en", "ru", "uk"));
        list.add(new ModelPack("fr-de", 31, "fr", "de"));
        list.add(new ModelPack("nl-sv-no-da-is-af", 37, "nl", "sv", "no", "da", "is", "af"));
        list.add(new ModelPack("pl-cs-sk", 30, "pl", "cs", "sk"));
        list.add(new ModelPack("hi-mr-ur", 30, "hi", "mr", "ur"));
        list.add(new ModelPack("zh", 36, "zh"));
        list.add(new ModelPack("ja", 37, "ja"));
        list.add(new ModelPack("ko", 36, "ko"));
        list.add(new ModelPack("ar", 30, "ar"));
        list.add(new ModelPack("tr-az", 30, "tr", "az"));
        list.add(new ModelPack("vi", 35, "vi"));
        list.add(new ModelPack("id-ms", 30, "id", "ms"));
        list.add(new ModelPack("he", 36, "he"));
        list.add(new ModelPack("el", 34, "el"));
        list.add(new ModelPack("ro-sq", 35, "ro", "sq"));
        list.add(new ModelPack("hu-fi-et", 36, "hu", "fi", "et"));
        list.add(new ModelPack("bg-sr-hr-bs-sl-mk", 35, "bg", "sr", "hr", "bs", "sl", "mk"));
        list.add(new ModelPack("ta-te-kn-ml", 37, "ta", "te", "kn", "ml"));
        list.add(new ModelPack("gu-bn-pa-si-or-as", 37, "gu", "bn", "pa", "si", "or", "as"));
        list.add(new ModelPack("bn", 34, "bn"));
        list.add(new ModelPack("fa", 34, "fa"));
        list.add(new ModelPack("th-lo", 35, "th", "lo"));
        list.add(new ModelPack("uz", 33, "uz"));
        list.add(new ModelPack("kk-ky", 36, "kk", "ky"));
        list.add(new ModelPack("ka-hy", 35, "ka", "hy"));
        list.add(new ModelPack("lt-lv", 35, "lt", "lv"));
        list.add(new ModelPack("be", 35, "be"));
        list.add(new ModelPack("yue", 38, "yue"));
        list.add(new ModelPack("am", 35, "am"));
        list.add(new ModelPack("en-fa", 29, "en", "fa"));
        list.add(new ModelPack("en-km", 29, "en", "km"));
        list.add(new ModelPack("tg", 35, "tg"));
        list.add(new ModelPack("tk", 35, "tk"));
        list.add(new ModelPack("tt-ba", 36, "tt", "ba"));
        list.add(new ModelPack("mn", 35, "mn"));
        list.add(new ModelPack("my", 34, "my"));
        list.add(new ModelPack("ku", 35, "ku-Kurmanji", "ku-Sorani"));
        CATALOG = Collections.unmodifiableList(list);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<DownloadListener> LISTENERS =
            new CopyOnWriteArrayList<DownloadListener>();
    /** Running or waiting, by pack id. */
    private static final Map<String, Job> JOBS = new ConcurrentHashMap<String, Job>();
    private static final Map<String, DownloadError> ERRORS =
            new ConcurrentHashMap<String, DownloadError>();
    private static final ExecutorService DOWNLOADER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TinyAsrModelDownload");
        t.setDaemon(true);
        return t;
    });

    private RamblerTinyAsrModels() {
    }

    public static File modelsDir(Context context) {
        if (context == null) {
            return null;
        }
        Context app = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        return new File(app.getFilesDir(), MODELS_DIR_NAME);
    }

    public static File vadFile(Context context) {
        File dir = modelsDir(context);
        return dir == null ? null : new File(dir, VAD_FILE_NAME);
    }

    public static File packFile(Context context, ModelPack pack) {
        File dir = modelsDir(context);
        return (dir == null || pack == null) ? null : new File(dir, pack.localFileName());
    }

    public static ModelPack findPackById(String id) {
        if (id == null) {
            return null;
        }
        for (ModelPack pack : CATALOG) {
            if (pack.id.equals(id)) {
                return pack;
            }
        }
        return null;
    }

    public static boolean isVadInstalled(Context context) {
        File f = vadFile(context);
        return f != null && f.isFile() && f.length() > 100_000L;
    }

    public static boolean isPackInstalled(Context context, ModelPack pack) {
        File f = packFile(context, pack);
        return f != null && f.isFile() && f.length() > 1_000_000L;
    }

    public static List<ModelPack> installedPacks(Context context) {
        List<ModelPack> installed = new ArrayList<ModelPack>();
        if (context == null) {
            return installed;
        }
        for (ModelPack pack : CATALOG) {
            if (isPackInstalled(context, pack)) {
                installed.add(pack);
            }
        }
        return installed;
    }

    public static boolean hasAnyReadyModel(Context context) {
        return isVadInstalled(context) && !installedPacks(context).isEmpty();
    }

    public static List<String> installedLanguageCodes(Context context) {
        LinkedHashSet<String> codes = new LinkedHashSet<String>();
        for (ModelPack pack : installedPacks(context)) {
            codes.addAll(pack.languages);
        }
        return new ArrayList<String>(codes);
    }

    public static long totalInstalledBytes(Context context) {
        long total = 0L;
        File dir = modelsDir(context);
        if (dir == null || !dir.isDirectory()) {
            return 0L;
        }
        File[] files = dir.listFiles();
        if (files == null) {
            return 0L;
        }
        for (File f : files) {
            if (f.isFile() && (f.getName().endsWith(".tzf")
                    || VAD_FILE_NAME.equals(f.getName())
                    || LANGUAGE_CHECK.localFileName().equals(f.getName()))) {
                total += f.length();
            }
        }
        return total;
    }

    /**
     * The installed pack for the chosen language, or for {@code activeLocaleTag} when none was
     * chosen. Null when it isn't downloaded: another language would only write down nonsense.
     */
    public static ResolvedModel resolveReadyModel(
            Context context, String chosenLanguage, String activeLocaleTag) {
        if (context == null || !isVadInstalled(context)) {
            return null;
        }
        String wanted = wantedLanguage(chosenLanguage, activeLocaleTag);
        List<String> spoken = spokenLanguages(context);
        ModelPack best = null;
        int bestShared = -1;
        for (ModelPack pack : installedPacks(context)) {
            if (pack.findMatchingLanguageCode(wanted) == null) {
                continue;
            }
            // Switching is instant when the same pack has the user's other languages too.
            List<String> shared = new ArrayList<String>(spoken);
            shared.retainAll(pack.languages);
            if (shared.size() > bestShared) {
                best = pack;
                bestShared = shared.size();
            }
        }
        return best == null ? null : new ResolvedModel(
                best, packFile(context, best), vadFile(context),
                best.findMatchingLanguageCode(wanted));
    }

    /** The languages the user switches between, or none if they only speak one offline. */
    static List<String> spokenLanguages(Context context) {
        List<String> spoken = RamblerEnhancementsSettings.readLocalAsrLanguages(context);
        if (!spoken.isEmpty()) {
            spoken.retainAll(installedLanguageCodes(context));
        }
        return spoken.size() < 2
                ? Collections.<String>emptyList()
                : spoken.subList(0, Math.min(spoken.size(), MAX_SPOKEN_LANGUAGES));
    }

    /**
     * What to dictate in now. With several languages that is the last one used, until the user
     * changes the keyboard to another of them.
     */
    static String languageToUse(Context context, String keyboardTag) {
        String current = RamblerEnhancementsSettings.readLocalAsrLanguage(context);
        List<String> spoken = spokenLanguages(context);
        if (spoken.isEmpty()) {
            return current;
        }
        String keyboard = matchLanguage(spoken, keyboardTag);
        boolean keyboardChanged = !String.valueOf(keyboardTag).equals(
                RamblerEnhancementsSettings.readLocalAsrLanguageKeyboard(context));
        if (keyboard != null && (keyboardChanged || !spoken.contains(current))) {
            current = keyboard;
        } else if (!spoken.contains(current)) {
            current = spoken.get(0);
        }
        useLanguage(context, current, keyboardTag);
        return current;
    }

    /** Remembers the language for the next dictation. */
    static void useLanguage(Context context, String code, String keyboardTag) {
        if (!code.equals(RamblerEnhancementsSettings.readLocalAsrLanguage(context))) {
            RamblerEnhancementsSettings.writeLocalAsrLanguage(context, code);
        }
        if (!String.valueOf(keyboardTag).equals(
                RamblerEnhancementsSettings.readLocalAsrLanguageKeyboard(context))) {
            RamblerEnhancementsSettings.writeLocalAsrLanguageKeyboard(context, keyboardTag);
        }
    }

    static String nextLanguage(List<String> spoken, String current) {
        return spoken.get((spoken.indexOf(current) + 1) % spoken.size());
    }

    /** What the user picked in the settings: nothing, one language, or several to switch between. */
    static boolean pickLanguages(Context context, List<String> codes) {
        String keyboardTag = RamblerTinyAsrRuntime.resolveActiveLocaleTag(context);
        String current = RamblerEnhancementsSettings.readLocalAsrLanguage(context);
        if (codes.isEmpty()) {
            current = RamblerEnhancementsSettings.LOCAL_ASR_LANG_AUTO;
        } else if (!codes.contains(current)) {
            String keyboard = matchLanguage(codes, keyboardTag);
            current = keyboard != null ? keyboard : codes.get(0);
        }
        return RamblerEnhancementsSettings.writeLocalAsrLanguages(
                        context, codes.size() < 2 ? Collections.<String>emptyList() : codes)
                && RamblerEnhancementsSettings.writeLocalAsrLanguage(context, current)
                && RamblerEnhancementsSettings.writeLocalAsrLanguageKeyboard(context, keyboardTag);
    }

    /** Whether the phone says so when a dictation sounds like another of the user's languages. */
    static boolean suggestsLanguage(Context context) {
        return RamblerEnhancementsSettings.readLocalAsrSuggestLanguage(context)
                && isPackInstalled(context, LANGUAGE_CHECK)
                && isVadInstalled(context);
    }

    /** @return false if the choice couldn't be saved */
    static boolean setSuggestsLanguage(Context context, boolean on) {
        if (!RamblerEnhancementsSettings.writeLocalAsrSuggestLanguage(context, on)) {
            return false;
        }
        if (!on) {
            cancelDownload(LANGUAGE_CHECK);
            deleteFile(packFile(context, LANGUAGE_CHECK));
        } else if (!isPackInstalled(context, LANGUAGE_CHECK)) {
            startDownload(context, LANGUAGE_CHECK);
        }
        return true;
    }

    private static void deleteFile(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    /** A short sign for a language, such as EN. */
    static String languageSign(String code) {
        if ("ku-Kurmanji".equals(code)) {
            return "KMR";
        }
        return "ku-Sorani".equals(code) ? "CKB" : code.toUpperCase(Locale.ROOT);
    }

    static String wantedLanguage(String chosenLanguage, String activeLocaleTag) {
        return chosenLanguage == null
                || chosenLanguage.isEmpty()
                || RamblerEnhancementsSettings.LOCAL_ASR_LANG_AUTO.equalsIgnoreCase(chosenLanguage)
                ? activeLocaleTag
                : chosenLanguage;
    }

    /** Why nothing can be dictated right now, naming the language that is missing. */
    static String missingLanguageMessage(Context context, String activeLocaleTag) {
        String wanted = wantedLanguage(
                RamblerEnhancementsSettings.readLocalAsrLanguage(context), activeLocaleTag);
        ModelPack pack = packToDownload(wanted, Collections.<String>emptyList());
        if (pack == null) {
            return RamblerText.format(context, R.string.rambler_local_asr_toast_unsupported,
                    languageDisplayName(context, wanted));
        }
        String language = languageDisplayName(context, pack.findMatchingLanguageCode(wanted));
        for (ModelPack candidate : CATALOG) {
            if (candidate.findMatchingLanguageCode(wanted) != null
                    && downloadPercent(candidate) != NOT_DOWNLOADING) {
                return RamblerText.format(
                        context, R.string.rambler_local_asr_toast_downloading, language);
            }
        }
        return RamblerText.format(context, R.string.rambler_local_asr_toast_no_pack, language);
    }

    /**
     * The languages the user types in: the active keyboard's, the other enabled ones, then the
     * phone's.
     */
    static List<String> keyboardLanguageTags(Context context) {
        LinkedHashSet<String> tags = new LinkedHashSet<String>();
        tags.add(RamblerTinyAsrRuntime.resolveActiveLocaleTag(context));
        try {
            InputMethodManager imm =
                    (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
            for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
                if (!context.getPackageName().equals(info.getPackageName())) {
                    continue;
                }
                for (InputMethodSubtype subtype : imm.getEnabledInputMethodSubtypeList(info, true)) {
                    String tag = RamblerTinyAsrRuntime.localeTag(subtype);
                    if (tag != null) {
                        tags.add(tag);
                    }
                }
            }
        } catch (Throwable err) {
            RamblerLog.w(TAG, "Could not read the keyboard languages", err);
        }
        LocaleList phone = LocaleList.getDefault();
        for (int i = 0; i < phone.size(); i++) {
            tags.add(phone.get(i).toLanguageTag());
        }
        return new ArrayList<String>(tags);
    }

    /**
     * The pack to download for a language. Several can have the same one, so the pack that also
     * covers most of the user's other languages wins, then a pack made only for this language.
     */
    static ModelPack packToDownload(String languageTag, List<String> userLanguageTags) {
        ModelPack best = null;
        int bestScore = -1;
        for (ModelPack pack : CATALOG) {
            if (pack.findMatchingLanguageCode(languageTag) == null) {
                continue;
            }
            Set<String> covered = new HashSet<String>();
            for (String tag : userLanguageTags) {
                covered.add(pack.findMatchingLanguageCode(tag));
            }
            covered.remove(null);
            int score = covered.size() * 2 + (pack.languages.size() == 1 ? 1 : 0);
            if (score > bestScore) {
                best = pack;
                bestScore = score;
            }
        }
        return best;
    }

    /** Packs worth offering for the user's languages, leaving out languages already installed. */
    static List<ModelPack> suggestedPacks(Context context, List<String> userLanguageTags) {
        LinkedHashSet<ModelPack> suggested = new LinkedHashSet<ModelPack>();
        List<ModelPack> covering = installedPacks(context);
        for (String tag : userLanguageTags) {
            boolean covered = false;
            for (ModelPack pack : covering) {
                covered |= pack.findMatchingLanguageCode(tag) != null;
            }
            ModelPack pack = covered ? null : packToDownload(tag, userLanguageTags);
            if (pack != null) {
                suggested.add(pack);
                covering.add(pack);
            }
        }
        return new ArrayList<ModelPack>(suggested);
    }

    /** Every language that isn't installed yet, in catalog order. */
    static List<String> downloadableLanguageCodes(Context context) {
        LinkedHashSet<String> codes = new LinkedHashSet<String>();
        for (ModelPack pack : CATALOG) {
            codes.addAll(pack.languages);
        }
        codes.removeAll(installedLanguageCodes(context));
        return new ArrayList<String>(codes);
    }

    /** The name of a language, in the language the settings are shown in. */
    static String languageDisplayName(Context context, String code) {
        Locale ui = Locale.forLanguageTag(RamblerText.resolveLanguageTag(context));
        String name = languageNameInSentence(context, code);
        return name.isEmpty() ? name : name.substring(0, 1).toUpperCase(ui) + name.substring(1);
    }

    /** Many languages don't write their names with a capital letter. */
    static String languageNameInSentence(Context context, String code) {
        if (code == null || code.isEmpty()) {
            return "";
        }
        Locale ui = Locale.forLanguageTag(RamblerText.resolveLanguageTag(context));
        int dialect = code.toLowerCase(Locale.ROOT).startsWith("ku-") ? 3 : 0;
        String name = Locale.forLanguageTag(dialect > 0 ? "ku" : code).getDisplayLanguage(ui);
        if (name.isEmpty()) {
            return code;
        }
        return dialect > 0 ? name + " (" + code.substring(dialect) + ")" : name;
    }

    public static boolean deletePack(Context context, ModelPack pack) {
        if (context == null || pack == null) {
            return false;
        }
        RamblerTinyAsrRuntime.unloadModelsAsync();
        File f = packFile(context, pack);
        boolean deleted = f == null || !f.exists() || f.delete();
        List<ModelPack> left = installedPacks(context);
        // Nothing is left to use it, so storage goes back to 0 MB.
        if (left.isEmpty() && JOBS.isEmpty()) {
            deleteFile(vadFile(context));
            deleteFile(packFile(context, LANGUAGE_CHECK));
        }
        if (deleted) {
            List<String> installed = installedLanguageCodes(context);
            List<String> spoken = RamblerEnhancementsSettings.readLocalAsrLanguages(context);
            if (spoken.removeIf(code -> pack.languages.contains(code) && !installed.contains(code))) {
                RamblerEnhancementsSettings.writeLocalAsrLanguages(
                        context, spoken.size() < 2 ? Collections.<String>emptyList() : spoken);
            }
            if (!installed.contains(RamblerEnhancementsSettings.readLocalAsrLanguage(context))) {
                // A restored backup can name languages that were never downloaded here.
                spoken.retainAll(installed);
                RamblerEnhancementsSettings.writeLocalAsrLanguage(context, spoken.isEmpty()
                        ? RamblerEnhancementsSettings.LOCAL_ASR_LANG_AUTO : spoken.get(0));
            }
        }
        return deleted;
    }

    public static void addDownloadListener(DownloadListener listener) {
        if (listener != null) {
            LISTENERS.addIfAbsent(listener);
        }
    }

    public static void removeDownloadListener(DownloadListener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    /** 0 to 100, {@link #WAITING} behind another download, or {@link #NOT_DOWNLOADING}. */
    static int downloadPercent(ModelPack pack) {
        Job job = JOBS.get(pack.id);
        return job == null ? NOT_DOWNLOADING : job.percent;
    }

    /** What went wrong the last time, until it is tried again. */
    static DownloadError downloadError(ModelPack pack) {
        return ERRORS.get(pack.id);
    }

    static void cancelDownload(ModelPack pack) {
        Job job = JOBS.remove(pack.id);
        if (job != null) {
            job.cancelled = true;
            notifyListeners(pack, true);
        }
    }

    /** Downloads one after the other, in the order they were asked for. */
    static void startDownload(Context context, ModelPack pack) {
        Context app = context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        Job job = new Job(pack);
        if (JOBS.putIfAbsent(pack.id, job) != null) {
            return;
        }
        ERRORS.remove(pack.id);
        DOWNLOADER.execute(() -> runDownload(app, job));
        notifyListeners(pack, true);
    }

    private static void runDownload(Context app, Job job) {
        if (job.cancelled) {
            return;
        }
        ModelPack pack = job.pack;
        DownloadError error = null;
        try {
            publishPercent(job, 0);
            File dir = modelsDir(app);
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new NoSpaceException();
            }
            boolean needVad = !isVadInstalled(app);
            if (needVad) {
                downloadAndGunzip(BASE_DOWNLOAD_URL + VAD_REMOTE_NAME, vadFile(app), null, job, 0, 6);
            }
            downloadAndGunzip(
                    pack.downloadUrl(), packFile(app, pack), pack.header, job, needVad ? 6 : 0, 100);
            RamblerLog.i(TAG, "downloaded pack=" + pack.id);
        } catch (CancelledException cancelled) {
            RamblerLog.i(TAG, "download cancelled pack=" + pack.id);
        } catch (Throwable err) {
            RamblerLog.w(TAG, "download failed pack=" + pack.id, err);
            error = errorKind(app, err);
        }
        // Not when it was cancelled, as the same pack may be waiting again by now.
        if (JOBS.remove(pack.id, job)) {
            if (error != null) {
                ERRORS.put(pack.id, error);
            }
            notifyListeners(pack, true);
            // Restored from a backup, or all languages were deleted in between.
            if (error == null && pack != LANGUAGE_CHECK
                    && RamblerEnhancementsSettings.readLocalAsrSuggestLanguage(app)
                    && !isPackInstalled(app, LANGUAGE_CHECK)) {
                startDownload(app, LANGUAGE_CHECK);
            }
        }
    }

    static DownloadError errorKind(Context context, Throwable err) {
        File files = context.getFilesDir();
        if (err instanceof NoSpaceException || files.getUsableSpace() < MIN_FREE_BYTES) {
            return DownloadError.NO_SPACE;
        }
        return err instanceof UnexpectedAnswerException
                ? DownloadError.OTHER
                : DownloadError.NO_CONNECTION;
    }

    private static final class Job {
        final ModelPack pack;
        volatile int percent = WAITING;
        volatile boolean cancelled;

        Job(ModelPack pack) {
            this.pack = pack;
        }
    }

    private static final class CancelledException extends IOException {
    }

    static final class NoSpaceException extends IOException {
    }

    /** The server answered, but not with the file. */
    static final class UnexpectedAnswerException extends IOException {
        UnexpectedAnswerException(String message) {
            super(message);
        }
    }

    private static void downloadAndGunzip(
            String urlStr,
            File destination,
            String requiredAsciiPrefix,
            Job job,
            int pctStart,
            int pctEnd) throws IOException {
        File tmp = new File(destination.getParentFile(), destination.getName() + ".tmp");
        if (tmp.exists()) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "GboardRamblerEnhancements");

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == 307
                    || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new UnexpectedAnswerException("Empty redirect location");
                }
                conn = (HttpURLConnection) new URL(url, loc).openConnection();
                conn.setInstanceFollowRedirects(true);
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setRequestProperty("User-Agent", "GboardRamblerEnhancements");
                code = conn.getResponseCode();
            }
            if (code < 200 || code >= 300) {
                throw new UnexpectedAnswerException("HTTP " + code);
            }

            long contentLength = conn.getContentLengthLong();
            // The unpacked file is larger, by an amount only known at the end.
            if (destination.getParentFile().getUsableSpace() < contentLength * 2 + MIN_FREE_BYTES) {
                throw new NoSpaceException();
            }
            CountingInputStream counted = new CountingInputStream(
                    new BufferedInputStream(conn.getInputStream(), 32 * 1024));
            GZIPInputStream gzip = new GZIPInputStream(counted, 32 * 1024);
            FileOutputStream out = new FileOutputStream(tmp);
            byte[] buf = new byte[32 * 1024];
            int lastPct = pctStart;
            int headerLength = requiredAsciiPrefix == null ? 0 : requiredAsciiPrefix.length();
            long totalWritten = 0L;
            try {
                // A slow connection can hand over the first bytes one by one.
                int n = 0;
                while (n < headerLength) {
                    int read = gzip.read(buf, n, buf.length - n);
                    if (read < 0) {
                        throw new UnexpectedAnswerException("Downloaded file header too short");
                    }
                    n += read;
                }
                for (int i = 0; i < headerLength; i++) {
                    if ((buf[i] & 0xFF) != requiredAsciiPrefix.charAt(i)) {
                        throw new UnexpectedAnswerException("Unexpected model file format");
                    }
                }
                for (; n >= 0; n = gzip.read(buf)) {
                    if (job.cancelled) {
                        throw new CancelledException();
                    }
                    out.write(buf, 0, n);
                    totalWritten += n;
                    if (contentLength > 0L) {
                        int span = Math.max(1, pctEnd - pctStart);
                        int pct = pctStart + (int) Math.min(span, (counted.bytesRead * span) / contentLength);
                        if (pct > lastPct) {
                            lastPct = pct;
                            publishPercent(job, pct);
                        }
                    }
                }
                out.flush();
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
                try {
                    gzip.close();
                } catch (IOException ignored) {
                }
            }
            if (job.cancelled) {
                throw new CancelledException();
            }
            if (totalWritten <= 0L) {
                throw new UnexpectedAnswerException("Empty downloaded model file");
            }
            if (destination.exists() && !destination.delete()) {
                throw new IOException("Could not replace existing model file");
            }
            if (!tmp.renameTo(destination)) {
                throw new IOException("Could not finalize downloaded model file");
            }
        } catch (IOException err) {
            if (tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            throw err;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static void publishPercent(Job job, int percent) {
        job.percent = percent;
        if (!job.cancelled) {
            notifyListeners(job.pack, false);
        }
    }

    private static void notifyListeners(ModelPack pack, boolean startedOrEnded) {
        MAIN.post(() -> {
            for (DownloadListener listener : LISTENERS) {
                listener.onDownloadChanged(pack, startedOrEnded);
            }
        });
    }

    private static final class CountingInputStream extends InputStream {
        private final InputStream delegate;
        long bytesRead;

        CountingInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            int b = delegate.read();
            if (b >= 0) {
                bytesRead++;
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = delegate.read(b, off, len);
            if (n > 0) {
                bytesRead += n;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
