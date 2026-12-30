package ir.mravlm.adove;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ADOVE موبایل: پردازش صوت لوکال روی گوشی، ساخت جزوه با وب دیپ‌سیک (بدون کلید API)
 * یا اولما یا موتور آفلاین، و ساخت PDF — همه بدون سرور.
 */
public class MainActivity extends Activity {

    private static final int REQ_AUDIO = 101;
    private static final int REQ_TEXT = 102;
    private static final int REQ_DEEPSEEK = 103;
    private static final int REQ_LOGIN = 104;
    private static final int REQ_CONNECT = 105;
    private static final int REQ_AI_ANSWER = 106;
    private static final int REQ_PERMISSION = 55;

    private AppPrefs prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelFlag = new AtomicBoolean(false);
    private final StringBuilder logBuilder = new StringBuilder();

    private volatile boolean running;
    private volatile CompletableFuture<String> pendingDeepSeek;
    private volatile CompletableFuture<String> pendingAiAnswer;
    private volatile CompletableFuture<Boolean> pendingConnect;

    private String selectedAudioUri;
    private String selectedAudioName;
    private File selectedAudioFile;
    private String selectedTextUri;
    private String selectedTextName;

    private String lastPrimaryUri;
    private String lastPrimaryMime;
    private String lastHtmlUri;

    private Spinner modelSpinner;
    private Spinner langSpinner;
    private Spinner backendSpinner;
    private EditText titleInput;
    private EditText courseInput;
    private EditText profInput;
    private EditText linkInput;
    private ProgressBar progressBar;
    private ProgressBar modelProgress;
    private TextView audioName;
    private TextView engineStatus;
    private TextView statusText;
    private TextView logText;
    private TextView resultText;
    private TextView deepSeekStatus;
    private View resultCard;
    private FrameLayout renderHost;
    private Button btnMake;
    private Button btnTextOnly;
    private Button btnFromText;
    private Button btnCancel;
    private Button btnDownloadModel;
    private Button btnDownloadLink;
    private Button btnDeepSeekLogin;
    private Button btnOpen;
    private Button btnShare;
    private Button btnPickAudio;
    private Button btnDeleteModel;
    private Button btnDeleteAudio;
    private TextView footerLink;
    private ViewGroup content;

    /** ورودی‌های ثابت‌شده روی نخ اصلی برای اجرای کار در نخ پس‌زمینه. */
    private static final class Inputs {
        String title;
        String course;
        String professor;
        String backend;
        String language;
        String modelKey;
        String audioUri;
        String audioName;
        File audioFile;
        String textUri;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        prefs = new AppPrefs(this);

        modelSpinner = findViewById(R.id.modelSpinner);
        langSpinner = findViewById(R.id.langSpinner);
        backendSpinner = findViewById(R.id.backendSpinner);
        titleInput = findViewById(R.id.titleInput);
        courseInput = findViewById(R.id.courseInput);
        profInput = findViewById(R.id.profInput);
        linkInput = findViewById(R.id.linkInput);
        progressBar = findViewById(R.id.progressBar);
        modelProgress = findViewById(R.id.modelProgress);
        audioName = findViewById(R.id.audioName);
        engineStatus = findViewById(R.id.engineStatus);
        statusText = findViewById(R.id.statusText);
        logText = findViewById(R.id.logText);
        resultText = findViewById(R.id.resultText);
        deepSeekStatus = findViewById(R.id.deepSeekStatus);
        resultCard = findViewById(R.id.resultCard);
        renderHost = findViewById(R.id.renderHost);
        btnMake = findViewById(R.id.btnMake);
        btnTextOnly = findViewById(R.id.btnTextOnly);
        btnFromText = findViewById(R.id.btnFromText);
        btnCancel = findViewById(R.id.btnCancel);
        btnDownloadModel = findViewById(R.id.btnDownloadModel);
        btnDownloadLink = findViewById(R.id.btnDownloadLink);
        btnDeleteModel = findViewById(R.id.btnDeleteModel);
        btnDeleteAudio = findViewById(R.id.btnDeleteAudio);
        btnDeepSeekLogin = findViewById(R.id.btnDeepSeekLogin);
        btnOpen = findViewById(R.id.btnOpen);
        btnShare = findViewById(R.id.btnShare);
        btnPickAudio = findViewById(R.id.btnPickAudio);
        footerLink = findViewById(R.id.footerLink);
        content = findViewById(R.id.content);

        int savedBackend = prefs.getInt("backend", 0);
        if (savedBackend < 0 || savedBackend > 2) {
            savedBackend = 0;
        }
        backendSpinner.setSelection(savedBackend);
        langSpinner.setSelection(prefs.getInt("lang", 0));
        modelSpinner.setSelection(prefs.getInt("model", 0));
        titleInput.setText(prefs.getString("title", ""));
        courseInput.setText(prefs.getString("course", ""));
        profInput.setText(prefs.getString("prof", ""));
        footerLink.setOnClickListener(v -> FileStore.openUrl(this, "https://github.com/MRAVLM"));
        modelSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateEngineStatus();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        CrashLog.install(this);
        setupPressAnimations();

        btnPickAudio.setOnClickListener(v -> pickAudio());
        btnDownloadLink.setOnClickListener(v -> startLinkDownload());
        btnDeleteAudio.setOnClickListener(v -> startAudioDelete());
        btnMake.setOnClickListener(v -> {
            if (selectedAudioUri == null && selectedAudioFile == null) {
                toast("اول فایل صوتی جلسه را انتخاب کنید (یا صوت را از لینک دانلود کنید).");
                return;
            }
            startJob("notes");
        });
        btnTextOnly.setOnClickListener(v -> {
            if (selectedAudioUri == null && selectedAudioFile == null) {
                toast("اول فایل صوتی جلسه را انتخاب کنید.");
                return;
            }
            startJob("text");
        });
        btnFromText.setOnClickListener(v -> pickText());
        btnCancel.setOnClickListener(v -> {
            cancelFlag.set(true);
            CompletableFuture<String> pending = pendingAiAnswer;
            if (pending != null && !pending.isDone()) {
                pending.completeExceptionally(new IOException("لغو شد."));
            }
            setStatus("در حال توقف…");
        });
        btnDownloadModel.setOnClickListener(v -> startModelInstall());
        btnDeleteModel.setOnClickListener(v -> startModelDelete());
        btnDeepSeekLogin.setOnClickListener(v -> openDeepSeekLogin());
        btnOpen.setOnClickListener(v -> {
            if (lastPrimaryUri != null) {
                FileStore.openFile(this, lastPrimaryUri, lastPrimaryMime);
            }
        });
        btnShare.setOnClickListener(v -> {
            if (lastPrimaryUri != null) {
                FileStore.shareFile(this, lastPrimaryUri, lastPrimaryMime, "ADOVE");
            }
        });

        setBusy(false);
        updateEngineStatus();
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION);
        }
        animateContent();
    }

    @Override
    protected void onResume() {
        super.onResume();
    }

    @Override
    public void onBackPressed() {
        // در حالت پردازش، کاربر بتواند از اپ خارج شود: لغو و بستن.
        if (running) {
            cancelFlag.set(true);
            setStatus("در حال توقف و خروج…");
            toast("کار متوقف شد؛ اپ بسته می‌شود.");
            // کمی صبر تا نخ پس‌زمینه بتواند پاک‌سازی کند
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            }, 300);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_AI_ANSWER) {
            CompletableFuture<String> future = pendingAiAnswer;
            if (future != null && !future.isDone()) {
                if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                    try {
                        String text = readUriText(data.getData());
                        future.complete(text);
                    } catch (Exception e) {
                        future.completeExceptionally(new IOException("خواندن پاسخ هوش مصنوعی ناموفق بود: " + e.getMessage()));
                    }
                } else {
                    future.completeExceptionally(new IOException("انتخاب فایل پاسخ لغو شد."));
                }
            }
            return;
        }
        if (requestCode == REQ_CONNECT) {
            CompletableFuture<Boolean> future = pendingConnect;
            if (future != null && !future.isDone()) {
                future.complete(resultCode == RESULT_OK);
            }
            return;
        }
        if (requestCode == REQ_DEEPSEEK || requestCode == REQ_LOGIN) {
            handleDeepSeekResult(requestCode, resultCode, data);
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception ignored) {
        }
        if (requestCode == REQ_AUDIO) {
            selectedAudioUri = uri.toString();
            selectedAudioFile = null;
            selectedAudioName = displayName(uri, "audio");
            audioName.setText("فایل صوتی: " + selectedAudioName);
            prefs.setString("audio_name", selectedAudioName);
            updateDownloadState();
        } else if (requestCode == REQ_TEXT) {
            selectedTextUri = uri.toString();
            selectedTextName = displayName(uri, "متن");
            if (!running) {
                startJob("from_text");
            }
        }
    }

    private void handleDeepSeekResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_LOGIN) {
            if (resultCode == RESULT_OK) {
                deepSeekStatus.setText("حساب دیپ‌سیک آماده است.");
                prefs.setString("deepseek_ready", "1");
            } else {
                deepSeekStatus.setText("ورود کامل نشد. اگر وارد شده‌اید دوباره بررسی کنید.");
            }
            return;
        }
        CompletableFuture<String> future = pendingDeepSeek;
        if (future == null || future.isDone()) {
            return;
        }
        if (resultCode == RESULT_OK && data != null) {
            String path = data.getStringExtra(DeepSeekActivity.EXTRA_ANSWER_FILE);
            try {
                String answer = FileStore.readText(new File(path));
                future.complete(answer);
            } catch (Exception e) {
                future.completeExceptionally(new IOException("خواندن پاسخ دیپ‌سیک ناموفق بود: " + e.getMessage()));
            }
        } else {
            String error = data == null ? null : data.getStringExtra(DeepSeekActivity.RESULT_ERROR);
            future.completeExceptionally(new IOException(error == null ? "ساخت با دیپ‌سیک لغو شد." : error));
        }
    }

    // ------------------------- انتخاب فایل -------------------------

    private void pickAudio() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "video/mp4", "application/ogg"});
        try {
            startActivityForResult(intent, REQ_AUDIO);
        } catch (Exception e) {
            toast("انتخاب فایل ممکن نشد: " + e.getMessage());
        }
    }

    private void pickText() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/json", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQ_TEXT);
        } catch (Exception e) {
            toast("انتخاب فایل ممکن نشد: " + e.getMessage());
        }
    }

    private void openDeepSeekLogin() {
        Intent intent = new Intent(this, DeepSeekActivity.class);
        intent.putExtra(DeepSeekActivity.EXTRA_MODE, "login");
        startActivityForResult(intent, REQ_LOGIN);
    }

    /** انتخاب فایل متن پاسخ هوش مصنوعی از گوشی. */
    private void pickAiAnswer() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "application/json", "application/octet-stream"});
        try {
            startActivityForResult(intent, REQ_AI_ANSWER);
        } catch (Exception e) {
            toast("انتخاب فایل ممکن نشد: " + e.getMessage());
        }
    }

    private String displayName(Uri uri, String fallback) {
        String name = null;
        Cursor cursor = null;
        try {
            cursor = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
            }
        } catch (Exception ignored) {
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
        if (name == null || name.trim().isEmpty()) {
            name = uri.getLastPathSegment();
        }
        if (name == null || name.trim().isEmpty()) {
            name = fallback;
        }
        return name;
    }

    private String readUriText(Uri uri) throws IOException {
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("فایل انتخاب‌شده باز نشد.");
        }
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            byte[] data = out.toByteArray();
            if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
                return new String(data, 3, data.length - 3, java.nio.charset.StandardCharsets.UTF_8);
            }
            return new String(data, java.nio.charset.StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    // ------------------------- کنترل رابط -------------------------

    private void ui(Runnable runnable) {
        ui.post(runnable);
    }

    private void toast(final String message) {
        ui(() -> Toast.makeText(this, message, Toast.LENGTH_LONG).show());
    }

    private void setStatus(final String message) {
        ui(() -> statusText.setText(message));
    }

    private void progress(final int percent, final String status) {
        ui(() -> {
            progressBar.setProgress(Math.max(0, Math.min(100, percent)));
            statusText.setText(status);
        });
    }

    private void log(final String message) {
        ui(() -> {
            logBuilder.append("• ").append(message).append('\n');
            logText.setText(logBuilder.toString());
        });
    }

    private void setBusy(final boolean busy) {
        ui(() -> {
            btnMake.setEnabled(!busy);
            btnTextOnly.setEnabled(!busy);
            btnFromText.setEnabled(!busy);
            btnDownloadModel.setEnabled(!busy);
            btnDownloadLink.setEnabled(!busy);
            btnDeleteModel.setEnabled(!busy);
            btnDeleteAudio.setEnabled(!busy);
            btnPickAudio.setEnabled(!busy);
            btnDeepSeekLogin.setEnabled(!busy);
            btnCancel.setEnabled(busy);
        });
    }

    private void updateEngineStatus() {
        ModelManager.Spec spec = ModelManager.spec(currentModelKey());
        engineStatus.setText(ModelManager.describe(this, spec));
        updateDownloadState();
    }

    /** قانون واحد دانلود: هر چیزی که دانلود شده، دکمه دانلود ندارد تا وقتی حذف شود. */
    private void updateDownloadState() {
        if (btnDownloadModel == null) {
            return;
        }
        ModelManager.Spec spec = ModelManager.spec(currentModelKey());
        boolean installed = ModelManager.isInstalled(this, spec);
        btnDownloadModel.setVisibility(installed ? View.GONE : View.VISIBLE);
        btnDeleteModel.setVisibility(installed ? View.VISIBLE : View.GONE);
        boolean hasDownloadedAudio = selectedAudioFile != null && selectedAudioFile.exists();
        btnDownloadLink.setVisibility(hasDownloadedAudio ? View.GONE : View.VISIBLE);
        btnDeleteAudio.setVisibility(hasDownloadedAudio ? View.VISIBLE : View.GONE);
    }

    private String currentModelKey() {
        int pos = modelSpinner == null ? 0 : modelSpinner.getSelectedItemPosition();
        return pos == 1 ? "base" : "tiny";
    }

    private Inputs snapshotInputs() {
        Inputs in = new Inputs();
        String title = titleInput.getText().toString().trim();
        in.title = title.isEmpty() ? "جلسه کلاس" : title;
        in.course = courseInput.getText().toString().trim();
        in.professor = profInput.getText().toString().trim();
        int backendPos = backendSpinner.getSelectedItemPosition();
        in.backend = backendPos == 1 ? "keyless" : backendPos == 2 ? "offline" : "auto";
        int langPos = langSpinner.getSelectedItemPosition();
        in.language = langPos == 1 ? "en" : langPos == 2 ? "" : "fa";
        in.modelKey = currentModelKey();
        in.audioUri = selectedAudioUri;
        in.audioName = selectedAudioName;
        in.audioFile = selectedAudioFile;
        in.textUri = selectedTextUri;

        prefs.setInt("backend", backendPos);
        prefs.setInt("lang", langPos);
        prefs.setInt("model", modelSpinner.getSelectedItemPosition());
        prefs.setString("title", titleInput.getText().toString());
        prefs.setString("course", in.course);
        prefs.setString("prof", in.professor);
        return in;
    }

    private static final class Cancelled extends Exception {
    }

    private void checkCancel() throws Cancelled {
        if (cancelFlag.get()) {
            throw new Cancelled();
        }
    }

    // ------------------------- شروع کارها -------------------------

    private boolean beginJob() {
        if (running) {
            toast("یک کار در حال اجراست. صبر کنید یا توقف را بزنید.");
            return false;
        }
        running = true;
        cancelFlag.set(false);
        logBuilder.setLength(0);
        ui(() -> {
            logText.setText("");
            resultCard.setVisibility(View.GONE);
            progressBar.setProgress(0);
        });
        setBusy(true);
        return true;
    }

    private void startJob(final String kind) {
        if (!beginJob()) {
            return;
        }
        final Inputs inputs = snapshotInputs();
        io.execute(() -> {
            try {
                runPipeline(kind, inputs);
            } catch (Cancelled e) {
                setStatus("متوقف شد.");
                log("کار توسط کاربر متوقف شد.");
            } catch (Throwable t) {
                String message = t.getMessage() == null ? t.toString() : t.getMessage();
                setStatus("خطا: " + message);
                log("خطا: " + message);
                toast("خطا: " + message);
            } finally {
                running = false;
                setBusy(false);
            }
        });
    }

    private void startModelInstall() {
        if (!beginJob()) {
            return;
        }
        final Inputs inputs = snapshotInputs();
        io.execute(() -> {
            try {
                ModelManager.Spec spec = ModelManager.spec(inputs.modelKey);
                if (ModelManager.isInstalled(this, spec)) {
                    log("مدل از قبل نصب است.");
                    progress(100, "مدل آماده است.");
                } else {
                    installModelBlocking(spec, 0, 100);
                    progress(100, "مدل صوت نصب شد.");
                    toast("مدل صوت نصب شد.");
                }
            } catch (Cancelled e) {
                setStatus("دانلود مدل متوقف شد.");
            } catch (Throwable t) {
                String message = t.getMessage() == null ? t.toString() : t.getMessage();
                setStatus("خطا: " + message);
                log("خطا: " + message);
            } finally {
                ui(() -> {
                    modelProgress.setVisibility(View.GONE);
                    updateEngineStatus();
                });
                running = false;
                setBusy(false);
            }
        });
    }

    private void startModelDelete() {
        if (!beginJob()) {
            return;
        }
        final Inputs inputs = snapshotInputs();
        io.execute(() -> {
            try {
                ModelManager.Spec spec = ModelManager.spec(inputs.modelKey);
                ModelManager.delete(this, spec);
                log("مدل Whisper " + spec.key + " از گوشی حذف شد.");
                ui(() -> {
                    updateEngineStatus();
                    statusText.setText("مدل حذف شد. حالا می‌توانید دوباره دانلود کنید.");
                });
            } catch (Throwable t) {
                String message = t.getMessage() == null ? t.toString() : t.getMessage();
                setStatus("خطا: " + message);
                log("خطا: " + message);
            } finally {
                running = false;
                setBusy(false);
            }
        });
    }

    private void startAudioDelete() {
        if (!beginJob()) {
            return;
        }
        final File file = selectedAudioFile;
        io.execute(() -> {
            try {
                if (file != null && file.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                }
                log("صوت دانلودشده حذف شد.");
            } catch (Throwable t) {
                log("حذف صوت کامل نشد: " + t.getMessage());
            } finally {
                ui(() -> {
                    selectedAudioFile = null;
                    selectedAudioUri = null;
                    selectedAudioName = null;
                    audioName.setText(R.string.no_audio);
                    updateDownloadState();
                    statusText.setText("صوت حذف شد. حالا می‌توانید دوباره دانلود کنید.");
                });
                running = false;
                setBusy(false);
            }
        });
    }

    private void startLinkDownload() {
        final String raw = linkInput.getText().toString().trim();
        if (raw.isEmpty()) {
            toast("لینک کلاس Adobe Connect یا لینک مستقیم صوت را وارد کنید.");
            return;
        }
        final String url = AdobeConnectExtractor.normalizeUrl(raw);
        if (!beginJob()) {
            return;
        }
        io.execute(() -> {
            try {
                final boolean direct = AdobeConnectExtractor.isDirectAudioUrl(url);
                File audio;
                if (direct) {
                    progress(1, "شروع دانلود صوت از لینک…");
                    audio = downloadDirect(url, 0, 100);
                } else {
                    progress(1, "شروع استخراج صوت از کلاس Adobe Connect…");
                    log("لینک کلاس: " + url);
                    audio = extractConnectAudio(url);
                }
                selectedAudioFile = audio;
                selectedAudioUri = null;
                selectedAudioName = audio.getName();
                final long mb = Math.max(1, audio.length() / (1024 * 1024));
                final String label = direct ? "دانلود از لینک" : "استخراج از کلاس Adobe Connect";
                ui(() -> {
                    audioName.setText("فایل صوتی (" + label + "): " + selectedAudioName + " (" + mb + " مگابایت)");
                    updateDownloadState();
                    statusText.setText("صوت آماده شد. حالا «ساخت جزوه» را بزنید.");
                    progressBar.setProgress(100);
                });
                log("صوت آماده شد: " + selectedAudioName + " (" + mb + " مگابایت)");
            } catch (Cancelled e) {
                setStatus("دانلود متوقف شد.");
            } catch (Throwable t) {
                String message = t.getMessage() == null ? t.toString() : t.getMessage();
                setStatus("خطا: " + message);
                log("خطا: " + message);
            } finally {
                running = false;
                setBusy(false);
            }
        });
    }

    /** استخراج صوت از بسته ضبط Adobe Connect؛ اگر کلاس ورود بخواهد، پنجره ورود باز می‌شود. */
    private File extractConnectAudio(final String url) throws Exception {
        final File work = FileStore.workRoot(this);
        String token = AdobeConnectExtractor.sessionToken(url);
        if (token.isEmpty()) {
            token = AdobeConnectExtractor.cookieSession(this, url);
        }
        try {
            return AdobeConnectExtractor.extract(this, url, token, work, (percent, note) -> {
                checkCancel();
                progress(2 + percent * 92 / 100, note);
            }, cancelFlag);
        } catch (AdobeConnectExtractor.AuthNeededException e) {
            checkCancel();
            log("کلاس به ورود نیاز دارد؛ پنجره ورود باز شد…");
            final CompletableFuture<Boolean> future = new CompletableFuture<>();
            pendingConnect = future;
            ui(() -> {
                Intent intent = new Intent(this, ConnectActivity.class);
                intent.putExtra(ConnectActivity.EXTRA_URL, url);
                startActivityForResult(intent, REQ_CONNECT);
            });
            try {
                future.get(10, TimeUnit.MINUTES);
            } catch (TimeoutException te) {
                throw new IOException("زمان ورود به کلاس تمام شد.");
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("ورود به کلاس قطع شد.");
            } catch (ExecutionException ee) {
                throw new IOException("ورود به کلاس لغو شد.");
            } finally {
                pendingConnect = null;
            }
            checkCancel();
            String session = AdobeConnectExtractor.cookieSession(this, url);
            if (session.isEmpty()) {
                throw new IOException("نشست کلاس پیدا نشد. ورود کامل نشد یا کلاس عمومی نیست.");
            }
            log("نشست کلاس گرفته شد؛ استخراج دوباره…");
            return AdobeConnectExtractor.extract(this, url, session, work, (percent, note) -> {
                checkCancel();
                progress(2 + percent * 94 / 100, note);
            }, cancelFlag);
        }
    }

    private File downloadDirect(String url, int basePercent, int spanPercent) throws Exception {
        checkCancel();
        HttpURLConnection conn = null;
        try {
            URL u = new URL(url);
            conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(20000);
            conn.setReadTimeout(60000);
            conn.setRequestProperty("User-Agent", "ADOVE-mobile");
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("دانلود صوت ناموفق بود (کد " + code + ")");
            }
            String path = u.getPath() == null ? "" : u.getPath().toLowerCase(Locale.ROOT);
            String ext = ".mp3";
            for (String candidate : new String[]{".mp3", ".m4a", ".wav", ".ogg", ".aac", ".flac", ".mp4"}) {
                if (path.endsWith(candidate)) {
                    ext = candidate;
                    break;
                }
            }
            File work = FileStore.workRoot(this);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            File out = new File(work, "link-" + stamp + ext);
            long total = conn.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream os = new FileOutputStream(out)) {
                byte[] buffer = new byte[131072];
                long done = 0;
                long lastReport = 0;
                int n;
                while ((n = in.read(buffer)) > 0) {
                    checkCancel();
                    os.write(buffer, 0, n);
                    done += n;
                    if (done - lastReport > 262144) {
                        lastReport = done;
                        if (total > 0) {
                            int percent = basePercent + (int) (done * spanPercent / total);
                            progress(percent, "دانلود صوت: " + (done / (1024 * 1024)) + " از "
                                    + (total / (1024 * 1024)) + " مگابایت");
                        } else {
                            progress(basePercent, "دانلود صوت: " + (done / (1024 * 1024)) + " مگابایت");
                        }
                    }
                }
            }
            if (out.length() < 2000) {
                throw new IOException("فایل دانلودشده خیلی کوچک است؛ لینک را بررسی کنید.");
            }
            return out;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    // ------------------------- نصب مدل -------------------------

    private void installModelBlocking(final ModelManager.Spec spec, final int basePercent, final int spanPercent) throws Exception {
        ui(() -> {
            modelProgress.setVisibility(View.VISIBLE);
            modelProgress.setProgress(0);
        });
        ModelManager.downloadAndInstall(this, spec, (percent, note) -> {
            checkCancel();
            final int mapped = basePercent + percent * spanPercent / 100;
            ui(() -> {
                modelProgress.setProgress(percent);
                engineStatus.setText(note);
                if (spanPercent >= 100) {
                    progressBar.setProgress(mapped);
                    statusText.setText(note);
                }
            });
        }, cancelFlag);
        ui(() -> {
            modelProgress.setVisibility(View.GONE);
            updateEngineStatus();
        });
    }

    // ------------------------- خط لوله اصلی -------------------------

    private void runPipeline(String kind, Inputs inputs) throws Exception {
        final String title = inputs.title;
        final File out = FileStore.outDir(this, title);
        final File work = FileStore.workRoot(this);
        List<Segment> segments = new ArrayList<>();
        List<String> cleanLines;
        String rawForPrompt;

        if ("from_text".equals(kind)) {
            progress(5, "خواندن متن ورودی…");
            if (inputs.textUri == null) {
                throw new IOException("فایل متنی انتخاب نشده است.");
            }
            progress(10, "خواندن فایل متنی…");
            String text = readUriText(Uri.parse(inputs.textUri));
            if (text.trim().isEmpty()) {
                throw new IOException("فایل متنی خالی است.");
            }
            rawForPrompt = text;
            segments = Segment.fromPlainText(text);
            log("متن ورودی: " + segments.size() + " خط، " + text.length() + " کاراکتر");
        } else {
            // ۱) آماده‌سازی فایل صوتی
            progress(3, "آماده‌سازی فایل صوتی…");
            File audioFile;
            if (inputs.audioFile != null && inputs.audioFile.exists()) {
                audioFile = inputs.audioFile;
            } else if (inputs.audioUri != null) {
                String name = inputs.audioName == null ? "audio" : inputs.audioName;
                String ext = "";
                int dot = name.lastIndexOf('.');
                if (dot >= 0 && dot < name.length() - 1) {
                    ext = name.substring(dot).toLowerCase(Locale.ROOT);
                    if (ext.length() > 6 || !ext.matches("\\.[a-z0-9]+")) {
                        ext = "";
                    }
                }
                audioFile = new File(work, "input" + ext);
                ui(() -> progressBar.setProgress(4));
                setStatus("کپی فایل صوتی به حافظه برنامه…");
                FileStore.copyUriToFile(this, Uri.parse(inputs.audioUri), audioFile);
            } else {
                throw new IOException("فایل صوتی انتخاب نشده است.");
            }
            if (audioFile.length() < 1000) {
                throw new IOException("فایل صوتی خالی یا خیلی کوچک است.");
            }
            log("فایل صوتی: " + audioFile.getName() + " (" + (audioFile.length() / (1024 * 1024)) + " مگابایت)");
            checkCancel();

            // ۲) مدل صوت (در صورت نبود، دانلود خودکار)
            final ModelManager.Spec spec = ModelManager.spec(inputs.modelKey);
            if (!ModelManager.isInstalled(this, spec)) {
                log("مدل Whisper " + spec.key + " نصب نیست؛ دانلود خودکار شروع شد…");
                progress(5, "دانلود خودکار مدل صوت (حدود " + spec.sizeMb + " مگابایت)…");
                installModelBlocking(spec, 5, 20);
                log("مدل Whisper " + spec.key + " نصب شد.");
            }
            final ModelManager.Files files = ModelManager.files(this, spec);
            if (files == null) {
                throw new IOException("فایل‌های مدل صوت پیدا نشد. دوباره دانلود کنید.");
            }
            checkCancel();

            // ۳) رمزگشایی صوت و رونویسی لوکال
            progress(26, "رمزگشایی صوت…");
            log("شروع پردازش لوکال صوت با Whisper " + spec.key
                    + (inputs.language.isEmpty() ? " (تشخیص زبان خودکار)" : " (زبان " + inputs.language + ")"));
            WhisperEngine engine = new WhisperEngine(this, files, inputs.language);
            final List<Segment> collected = new ArrayList<>();
            final int[] chunkIndex = {0};
            try {
                long totalSamples = AudioDecoder.decode(audioFile, (samples, startSample) -> {
                    checkCancel();
                    chunkIndex[0]++;
                    double energy = WhisperEngine.rms(samples);
                    String text = "";
                    if (energy >= 0.0015) {
                        text = engine.transcribeChunk(samples);
                    }
                    if (text != null && !text.trim().isEmpty()) {
                        collected.add(new Segment(startSample / (double) AudioDecoder.RATE, text.trim()));
                    }
                    int percent = 28 + Math.min(32, 2 + chunkIndex[0] * 2);
                    progress(percent, "رونویسی صوت روی گوشی (بخش " + chunkIndex[0] + ")…");
                });
                log("صوت پردازش شد: " + chunkIndex[0] + " بخش، "
                        + String.format(Locale.US, "%.0f", totalSamples / (double) AudioDecoder.RATE) + " ثانیه");
            } finally {
                engine.close();
            }
            checkCancel();
            if (collected.isEmpty()) {
                throw new IOException("متنی از صوت استخراج نشد. کیفیت صوت یا زبان انتخابی را بررسی کنید.");
            }
            segments = collected;
            rawForPrompt = Segment.toRawText(segments);
            log("رونویسی تمام شد: " + segments.size() + " قطعه، "
                    + rawForPrompt.split("\\s+").length + " کلمه");
        }

        // ذخیره متن خام و قطعه‌ها
        File rawFile = new File(out, title + ".raw.txt");
        File segFile = new File(out, title + ".segments.json");
        FileStore.writeText(rawFile, rawForPrompt);
        FileStore.writeText(segFile, Segment.toJson(segments));

        if ("text".equals(kind)) {
            progress(95, "ذخیره متن…");
            String txtUri = FileStore.saveToDownloads(this, rawFile, title + ".txt", "text/plain");
            showResult("متن پیاده‌سازی آماده شد.", "متن خام در Downloads/ADOVE/" + title + ".txt ذخیره شد.",
                    txtUri, "text/plain", null);
            progress(100, "تمام شد (فقط متن).");
            return;
        }

        // ۴) تصحیح املایی
        progress(64, "تصحیح املایی…");
        List<String> rawLines = new ArrayList<>();
        for (Segment s : segments) {
            rawLines.add(s.text);
        }
        cleanLines = SpellFix.apply(rawLines, null);
        List<Segment> cleanedSegments = new ArrayList<>();
        for (int i = 0; i < segments.size(); i++) {
            cleanedSegments.add(new Segment(segments.get(i).start, cleanLines.get(i)));
        }
        segments = cleanedSegments;
        File txtFile = new File(out, title + ".txt");
        StringBuilder cleanText = new StringBuilder();
        for (String line : cleanLines) {
            cleanText.append(line).append('\n');
        }
        FileStore.writeText(txtFile, cleanText.toString());
        log("تصحیح املایی انجام شد (" + cleanLines.size() + " خط).");
        checkCancel();

        // ۵) ساخت HTML جزوه
        String html = null;
        String used = "";
        int backend = "auto".equals(inputs.backend) ? 0 : "keyless".equals(inputs.backend) ? 1 : 2;

        if (backend == 0 || backend == 1) {
            try {
                progress(68, "آماده‌سازی پرامپت برای هوش مصنوعی…");
                log("پرامپت ساخت جزوه: " + rawForPrompt.length() + " کاراکتر متن خام");
                String prompt = NotesHtml.buildPrompt(this, rawForPrompt);
                File promptFile = new File(out, title + ".prompt.txt");
                FileStore.writeText(promptFile, prompt);
                String answer = askUserForAiAnswer(prompt, promptFile);
                String doc = NotesHtml.ensureDocument(NotesHtml.cleanAnswer(answer), title);
                if (doc.trim().length() < 200) {
                    throw new IOException("پاسخ دیپ‌سیک کوتاه یا نامعتبر بود.");
                }
                html = doc;
                used = "وب دیپ‌سیک";
                log("پاسخ دیپ‌سیک دریافت شد: " + answer.length() + " کاراکتر.");
            } catch (Exception e) {
                checkCancel();
                String message = e.getMessage() == null ? e.toString() : e.getMessage();
                log("وب دیپ‌سیک کار نکرد: " + message);
                if (backend == 1) {
                    throw new IOException("ساخت جزوه با دیپ‌سیک ناموفق بود: " + message);
                }
            }
        }
        checkCancel();

        if (html == null) {
            progress(80, "ساخت جزوه ساده آفلاین (بدون مدل زبانی)…");
            html = NotesHtml.buildSimple(this, segments, cleanLines, title, inputs.course, inputs.professor);
            used = "موتور آفلاین (جزوه ساده)";
            log("جزوه ساده آفلاین ساخته شد.");
        }

        // ۶) ذخیره HTML و ساخت PDF
        File htmlFile = new File(out, title + ".html");
        FileStore.writeText(htmlFile, html);
        File pdfFile = new File(out, title + ".pdf");
        progress(86, "تبدیل HTML به PDF…");
        log("ساخت PDF با موتور WebView گوشی…");
        String renderDoc = NotesHtml.renderable(this, html);
        PdfRenderer.render(this, renderHost, renderDoc, pdfFile, title);
        checkCancel();
        log("PDF ساخته شد: " + (pdfFile.length() / 1024) + " کیلوبایت.");

        progress(96, "ذخیره خروجی در Downloads/ADOVE…");
        String pdfUri = FileStore.saveToDownloads(this, pdfFile, title + ".pdf", "application/pdf");
        String htmlUri = FileStore.saveToDownloads(this, htmlFile, title + ".html", "text/html");
        try {
            FileStore.saveToDownloads(this, txtFile, title + ".txt", "text/plain");
        } catch (Exception ignored) {
        }
        log("خروجی نهایی در Downloads/ADOVE ذخیره شد.");
        showResult("جزوه آماده شد — بک‌اند: " + used,
                "PDF: Downloads/ADOVE/" + title + ".pdf\nHTML: Downloads/ADOVE/" + title + ".html",
                pdfUri, "application/pdf", htmlUri);
        progress(100, "تمام شد.");
    }

    private void showResult(final String headline, final String details, final String primaryUri,
                            final String primaryMime, final String htmlUri) {
        lastPrimaryUri = primaryUri;
        lastPrimaryMime = primaryMime;
        lastHtmlUri = htmlUri;
        ui(() -> {
            resultText.setText(headline + "\n" + details);
            resultCard.setVisibility(View.VISIBLE);
            resultCard.setAlpha(0f);
            resultCard.setTranslationY(24f);
            resultCard.animate().alpha(1f).translationY(0f).setDuration(380L)
                    .setInterpolator(new DecelerateInterpolator()).start();
            btnOpen.setVisibility(View.VISIBLE);
            btnShare.setVisibility(View.VISIBLE);
        });
    }

    /** پرامپت را به کاربر می‌دهد تا در هوش مصنوعی دلخواه اجرا کند و فایل پاسخ را برگرداند. */
    private String askUserForAiAnswer(final String prompt, final File promptFile) throws Exception {
        checkCancel();
        try {
            FileStore.saveToDownloads(this, promptFile, promptFile.getName(), "text/plain");
        } catch (Exception ignored) {
        }
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("ADOVE prompt", prompt));
            }
        } catch (Exception ignored) {
        }
        final CompletableFuture<String> future = new CompletableFuture<>();
        pendingAiAnswer = future;
        ui(() -> {
            toast("پرامپت در کلیپ‌بورد و Downloads/ADOVE ذخیره شد. آن را به هوش مصنوعی بدهید و فایل پاسخ (HTML) را انتخاب کنید.");
            setStatus("در انتظار انتخاب فایل پاسخ هوش مصنوعی…");
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"text/*", "text/html", "application/*", "*/*"});
            try {
                startActivityForResult(intent, REQ_AI_ANSWER);
            } catch (Exception e) {
                future.completeExceptionally(new IOException("باز کردن انتخابگر فایل ممکن نشد: " + e.getMessage()));
            }
        });
        try {
            return future.get(30, TimeUnit.MINUTES);
        } catch (TimeoutException e) {
            throw new IOException("فایل پاسخ هوش مصنوعی در زمان مجاز انتخاب نشد.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            throw new IOException(cause == null || cause.getMessage() == null ? "ساخت جزوه لغو شد." : cause.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("اجرای انتخاب پاسخ قطع شد.");
        } finally {
            pendingAiAnswer = null;
        }
    }

    /** اجرای دیپ‌سیک از نخ پس‌زمینه: اکتیویتی WebView را باز می‌کند و منتظر پاسخ می‌ماند. */
    private String askDeepSeek(final String prompt) throws Exception {
        checkCancel();
        final File work = FileStore.workRoot(this);
        final File promptFile = new File(work, "deepseek_prompt.txt");
        final File answerFile = new File(work, "deepseek_answer.txt");
        FileStore.writeText(promptFile, prompt);
        if (answerFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            answerFile.delete();
        }
        final CompletableFuture<String> future = new CompletableFuture<>();
        pendingDeepSeek = future;
        ui(() -> {
            Intent intent = new Intent(this, DeepSeekActivity.class);
            intent.putExtra(DeepSeekActivity.EXTRA_MODE, "auto");
            intent.putExtra(DeepSeekActivity.EXTRA_PROMPT_FILE, promptFile.getAbsolutePath());
            intent.putExtra(DeepSeekActivity.EXTRA_ANSWER_FILE, answerFile.getAbsolutePath());
            startActivityForResult(intent, REQ_DEEPSEEK);
        });
        try {
            return future.get(30, TimeUnit.MINUTES);
        } catch (TimeoutException e) {
            throw new IOException("پاسخ دیپ‌سیک در زمان مجاز نرسید.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            throw new IOException(cause == null || cause.getMessage() == null ? "ساخت با دیپ‌سیک لغو شد." : cause.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("اجرای دیپ‌سیک قطع شد.");
        } finally {
            pendingDeepSeek = null;
        }
    }

    /** ورود نرم کارت‌ها از پایین با fade. */
    private void animateContent() {
        if (content == null) {
            return;
        }
        for (int i = 0; i < content.getChildCount(); i++) {
            View child = content.getChildAt(i);
            if (child.getId() == R.id.renderHost) {
                continue;
            }
            child.setAlpha(0f);
            child.setTranslationY(26f);
            child.animate().alpha(1f).translationY(0f)
                    .setStartDelay(i * 55L)
                    .setDuration(420L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        }
    }

    /** انیمیشن نرم فشرده‌شدن دکمه‌ها هنگام لمس. */
    private void setupPressAnimations() {
        int[] ids = {R.id.btnMake, R.id.btnDownloadLink, R.id.btnDownloadModel, R.id.btnDeleteModel,
                R.id.btnDeleteAudio, R.id.btnDeepSeekLogin, R.id.btnShare, R.id.btnOpen,
                R.id.btnPickAudio, R.id.btnTextOnly, R.id.btnFromText, R.id.btnCancel};
        for (int id : ids) {
            View v = findViewById(id);
            if (v == null) {
                continue;
            }
            v.setOnTouchListener((view, event) -> {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start();
                } else if (event.getAction() == MotionEvent.ACTION_UP
                        || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    view.animate().scaleX(1f).scaleY(1f).setDuration(160L)
                            .setInterpolator(new DecelerateInterpolator()).start();
                }
                return false;
            });
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pendingDeepSeek = null;
        pendingConnect = null;
        io.shutdownNow();
    }
}
