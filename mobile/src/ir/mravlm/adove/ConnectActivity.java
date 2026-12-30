package ir.mravlm.adove;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.TextView;

/**
 * پنجره ورود به کلاس Adobe Connect. اگر کلاس به حساب نیاز داشته باشد، کاربر
 * در همین WebView وارد می‌شود و نشست (BREEZESESSION) ذخیره می‌ماند. با دکمه
 * «ادامه و استخراج صوت» برمی‌گردد و برنامه بسته ضبط را با همان نشست می‌گیرد.
 */
public class ConnectActivity extends Activity {

    static final String EXTRA_URL = "url";

    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private WebView webView;
    private TextView statusView;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_deepseek);

        TextView titleView = findViewById(R.id.dsTitle);
        statusView = findViewById(R.id.dsStatus);
        Button reloadButton = findViewById(R.id.dsReload);
        Button closeButton = findViewById(R.id.dsClose);
        TextView footer = findViewById(R.id.footerLink);
        webView = findViewById(R.id.dsWebView);

        titleView.setText(R.string.connect_title);
        statusView.setText(R.string.connect_status);
        reloadButton.setText(R.string.connect_reload);
        closeButton.setText(R.string.connect_continue);
        footer.setOnClickListener(v -> FileStore.openUrl(this, "https://github.com/MRAVLM"));

        String url = AdobeConnectExtractor.normalizeUrl(getIntent().getStringExtra(EXTRA_URL));

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setUserAgentString(DESKTOP_UA);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        try {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        } catch (Exception ignored) {
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String loadedUrl) {
                handler.post(() -> {
                    if (statusView != null) {
                        statusView.setText(R.string.connect_status);
                    }
                });
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }
        });
        if (url.isEmpty()) {
            setResult(RESULT_CANCELED);
            finish();
            return;
        }
        webView.loadUrl(url);

        reloadButton.setOnClickListener(v -> webView.loadUrl(url));
        closeButton.setOnClickListener(v -> {
            try {
                CookieManager.getInstance().flush();
            } catch (Exception ignored) {
            }
            setResult(RESULT_OK);
            finish();
        });
    }

    @Override
    public void onBackPressed() {
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {
        }
        setResult(RESULT_OK);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.setWebViewClient(new WebViewClient());
                android.view.ViewParent parent = webView.getParent();
                if (parent instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) parent).removeView(webView);
                }
                webView.loadUrl("about:blank");
            } catch (Exception ignored) {
            }
            try {
                webView.destroy();
            } catch (Exception ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }
}
