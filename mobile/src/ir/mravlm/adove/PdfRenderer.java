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
import android.view.ViewGroup;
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
                    WebSettings settings = webView.getSettings();
                    settings.setJavaScriptEnabled(false);
                    settings.setAllowFileAccess(true);
                    settings.setBlockNetworkLoads(true);
                    webView.setBackgroundColor(0xFFFFFFFF);
                    host.removeAllViews();
                    host.addView(webView, new FrameLayout.LayoutParams(1, 1));
                    final boolean[] started = {false};
                    webView.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageFinished(WebView view, String url) {
                            if (started[0]) {
                                return;
                            }
                            started[0] = true;
                            // مکث کوتاه تا فونت‌ها و چیدمان کامل شود
                            handler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    printToPdf(activity, webView, host, outPdf, title, done);
                                }
                            }, 700);
                        }

                        @Override
                        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                            if (!done.isDone()) {
                                done.completeExceptionally(new IOException("بارگذاری HTML در WebView ناموفق بود: "
                                        + (error == null ? "" : error.getDescription())));
                            }
                        }
                    });
                    webView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "utf-8", null);
                } catch (Throwable t) {
                    done.completeExceptionally(t);
                }
            }
        });
        done.get(180, TimeUnit.SECONDS);
        if (!outPdf.exists() || outPdf.length() < 1200 || !hasPdfHeader(outPdf)) {
            throw new IOException("فایل PDF ساخته نشد یا خالی است.");
        }
    }

    private static void printToPdf(final Activity activity, final WebView webView, final FrameLayout host,
                                   final File outPdf, final String title, final CompletableFuture<Void> done) {
        try {
            final PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter("ADOVE");
            PrintAttributes attributes = new PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                    .setResolution(new PrintAttributes.Resolution("adove", "ADOVE", 300, 300))
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .setColorMode(PrintAttributes.COLOR_MODE_COLOR)
                    .build();
            final Handler handler = new Handler(Looper.getMainLooper());
            final boolean[] writeStarted = {false};
            adapter.onStart();
            adapter.onLayout(null, attributes, null, new PrintDocumentAdapter.LayoutResultCallback() {
                @Override
                public void onLayoutFinished(final PrintDocumentInfo info, boolean changed) {
                    if (writeStarted[0]) {
                        return;
                    }
                    writeStarted[0] = true;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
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
                                                try {
                                                    pfd.close();
                                                } catch (IOException ignored) {
                                                }
                                                finish();
                                                if (!done.isDone()) {
                                                    done.complete(null);
                                                }
                                            }

                                            @Override
                                            public void onWriteFailed(CharSequence error) {
                                                try {
                                                    pfd.close();
                                                } catch (IOException ignored) {
                                                }
                                                finish();
                                                if (!done.isDone()) {
                                                    done.completeExceptionally(new IOException("نوشتن PDF ناموفق بود: " + error));
                                                }
                                            }

                                            @Override
                                            public void onWriteCancelled() {
                                                try {
                                                    pfd.close();
                                                } catch (IOException ignored) {
                                                }
                                                finish();
                                                if (!done.isDone()) {
                                                    done.completeExceptionally(new IOException("ساخت PDF لغو شد."));
                                                }
                                            }

                                            private void finish() {
                                                try {
                                                    adapter.onFinish();
                                                } catch (Exception ignored) {
                                                }
                                                try {
                                                    host.removeAllViews();
                                                    webView.destroy();
                                                } catch (Exception ignored) {
                                                }
                                            }
                                        });
                            } catch (Throwable t) {
                                Log.e(TAG, "pdf write", t);
                                try {
                                    host.removeAllViews();
                                    webView.destroy();
                                } catch (Exception ignored) {
                                }
                                if (!done.isDone()) {
                                    done.completeExceptionally(t);
                                }
                            }
                        }
                    });
                }

                @Override
                public void onLayoutFailed(CharSequence error) {
                    try {
                        host.removeAllViews();
                        webView.destroy();
                    } catch (Exception ignored) {
                    }
                    if (!done.isDone()) {
                        done.completeExceptionally(new IOException("چیدمان PDF ناموفق بود: " + error));
                    }
                }
            }, null);
        } catch (Throwable t) {
            Log.e(TAG, "pdf layout", t);
            try {
                host.removeAllViews();
                webView.destroy();
            } catch (Exception ignored) {
            }
            if (!done.isDone()) {
                done.completeExceptionally(t);
            }
        }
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
