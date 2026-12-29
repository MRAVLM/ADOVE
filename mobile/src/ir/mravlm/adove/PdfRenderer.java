package ir.mravlm.adove;

import android.app.Activity;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.print.PageRange;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintDocumentInfo;
import android.util.Log;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * تبدیل HTML به PDF با WebView خود گوشی (بدون سرور و بدون کتابخانه بیرونی).
 * فونت فارسی و همه استایل‌ها داخل خود HTML تزریق شده‌اند.
 * همه کارهای WebView روی نخ اصلی انجام می‌شود و هیچ استثنایی از callbackهای چاپ بیرون نمی‌زند
 * (برای جلوگیری از کرش شدن برنامه).
 */
final class PdfRenderer {

    private static final String TAG = "AdovePdf";

    private PdfRenderer() {
    }

    /**
     * این متد را از نخ پس‌زمینه صدا بزنید؛ خودش کار WebView را روی نخ اصلی انجام می‌دهد.
     * پس از پایان، فایل PDF در outPdf ساخته شده است.
     */
    static void render(final Activity activity, final FrameLayout host, final String html,
                       final File outPdf, final String title) throws Exception {
        final CompletableFuture<Void> done = new CompletableFuture<>();
        final Handler handler = new Handler(Looper.getMainLooper());
        handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    final WebView webView = new WebView(activity);
                    webView.setVisibility(WebView.VISIBLE);
                    WebSettings settings = webView.getSettings();
                    settings.setJavaScriptEnabled(false);
                    settings.setAllowFileAccess(true);
                    try {
                        settings.setBlockNetworkLoads(true);
                    } catch (Exception ignored) {
                    }
                    webView.setBackgroundColor(0xFFFFFFFF);
                    host.removeAllViews();
                    host.addView(webView, new FrameLayout.LayoutParams(1, 1));
                    final boolean[] started = {false};
                    webView.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageFinished(final WebView view, String url) {
                            try {
                                if (started[0]) {
                                    return;
                                }
                                started[0] = true;
                                // مکث کوتاه تا فونت‌ها و چیدمان کامل شود
                                handler.postDelayed(new Runnable() {
                                    @Override
                                    public void run() {
                                        try {
                                            if (!done.isDone()) {
                                                printToPdf(activity, webView, host, outPdf, title, done, handler);
                                            }
                                        } catch (Throwable t) {
                                            Log.e(TAG, "print start", t);
                                            if (!done.isDone()) {
                                                done.completeExceptionally(t);
                                            }
                                        }
                                    }
                                }, 800);
                            } catch (Throwable t) {
                                if (!done.isDone()) {
                                    done.completeExceptionally(t);
                                }
                            }
                        }

                        @Override
                        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                            try {
                                // خطای منابع فرعی مهم نیست؛ فقط خطای خود صفحه
                                if (request != null && request.isForMainFrame() && !done.isDone()) {
                                    done.completeExceptionally(new IOException("بارگذاری HTML در WebView ناموفق بود: "
                                            + (error == null ? "" : error.getDescription())));
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                    webView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null);
                } catch (Throwable t) {
                    Log.e(TAG, "webview create", t);
                    if (!done.isDone()) {
                        done.completeExceptionally(t);
                    }
                }
            }
        });
        try {
            done.get(180, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IOException("ساخت PDF در زمان مجاز تمام نشد.");
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            throw new IOException(cause == null || cause.getMessage() == null
                    ? "ساخت PDF ناموفق بود." : cause.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("ساخت PDF قطع شد.");
        }
        if (!outPdf.exists() || outPdf.length() < 1200 || !hasPdfHeader(outPdf)) {
            throw new IOException("فایل PDF ساخته نشد یا خالی است.");
        }
    }

    private static void printToPdf(final Activity activity, final WebView webView, final FrameLayout host,
                                   final File outPdf, final String title, final CompletableFuture<Void> done,
                                   final Handler handler) {
        try {
            final PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter("ADOVE");
            PrintAttributes attributes = new PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setResolution(new PrintAttributes.Resolution("adove", "ADOVE", 300, 300))
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                    .build();
            final boolean[] writeStarted = {false};
            adapter.onStart();
            adapter.onLayout(null, attributes, new CancellationSignal(), new PrintDocumentAdapter.LayoutResultCallback() {
                @Override
                public void onLayoutFinished(final PrintDocumentInfo info, boolean changed) {
                    try {
                        if (writeStarted[0] || done.isDone()) {
                            return;
                        }
                        writeStarted[0] = true;
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    startWrite(adapter, webView, host, outPdf, done, handler);
                                } catch (Throwable t) {
                                    Log.e(TAG, "pdf write", t);
                                    cleanupLater(handler, host, webView);
                                    if (!done.isDone()) {
                                        done.completeExceptionally(t);
                                    }
                                }
                            }
                        });
                    } catch (Throwable t) {
                        Log.e(TAG, "layout finished", t);
                        cleanupLater(handler, host, webView);
                        if (!done.isDone()) {
                            done.completeExceptionally(t);
                        }
                    }
                }

                @Override
                public void onLayoutFailed(CharSequence error) {
                    try {
                        cleanupLater(handler, host, webView);
                        if (!done.isDone()) {
                            done.completeExceptionally(new IOException("چیدمان PDF ناموفق بود: " + error));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, new Bundle());
        } catch (Throwable t) {
            Log.e(TAG, "pdf layout", t);
            cleanupLater(handler, host, webView);
            if (!done.isDone()) {
                done.completeExceptionally(t);
            }
        }
    }

    private static void startWrite(final PrintDocumentAdapter adapter, final WebView webView,
                                   final FrameLayout host, final File outPdf,
                                   final CompletableFuture<Void> done, final Handler handler) throws Exception {
        if (outPdf.exists()) {
            //noinspection ResultOfMethodCallIgnored
            outPdf.delete();
        }
        final ParcelFileDescriptor pfd = ParcelFileDescriptor.open(outPdf,
                ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_READ_WRITE
                        | ParcelFileDescriptor.MODE_TRUNCATE);
        adapter.onWrite(new PageRange[]{PageRange.ALL_PAGES}, pfd, new CancellationSignal(),
                new PrintDocumentAdapter.WriteResultCallback() {
                    @Override
                    public void onWriteFinished(PageRange[] pages) {
                        // مهم: WebView را داخل همین callback نابود نمی‌کنیم؛
                        // نابودکردن WebView وسط callback بومی چاپ می‌تواند برنامه را کرش کند.
                        cleanupLater(handler, host, webView);
                        try {
                            adapter.onFinish();
                        } catch (Throwable ignored) {
                        }
                        try {
                            pfd.close();
                        } catch (Throwable ignored) {
                        }
                        if (!done.isDone()) {
                            done.complete(null);
                        }
                    }

                    @Override
                    public void onWriteFailed(CharSequence error) {
                        cleanupLater(handler, host, webView);
                        try {
                            adapter.onFinish();
                        } catch (Throwable ignored) {
                        }
                        try {
                            pfd.close();
                        } catch (Throwable ignored) {
                        }
                        if (!done.isDone()) {
                            done.completeExceptionally(new IOException("نوشتن PDF ناموفق بود: " + error));
                        }
                    }

                    @Override
                    public void onWriteCancelled() {
                        cleanupLater(handler, host, webView);
                        try {
                            adapter.onFinish();
                        } catch (Throwable ignored) {
                        }
                        try {
                            pfd.close();
                        } catch (Throwable ignored) {
                        }
                        if (!done.isDone()) {
                            done.completeExceptionally(new IOException("ساخت PDF لغو شد."));
                        }
                    }
                });
    }

    /** پاک‌سازی WebView با کمی تأخیر و روی نخ اصلی، بیرون از callback چاپ. */
    private static void cleanupLater(final Handler handler, final FrameLayout host, final WebView webView) {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    host.removeAllViews();
                } catch (Throwable ignored) {
                }
                try {
                    webView.destroy();
                } catch (Throwable ignored) {
                }
            }
        }, 600);
    }

    private static boolean hasPdfHeader(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] head = new byte[5];
            int n = in.read(head);
            return n >= 5 && head[0] == '%' && head[1] == 'P' && head[2] == 'D' && head[3] == 'F';
        } catch (IOException e) {
            return false;
        }
    }
}
