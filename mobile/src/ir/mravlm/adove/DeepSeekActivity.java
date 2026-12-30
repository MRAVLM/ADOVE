package ir.mravlm.adove;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;

/**
 * پل وب دیپ‌سیک بدون کلید API (سبک KeylessAgent) داخل WebView خود اپ.
 * کاربر یک بار وارد حساب می‌شود (نشست در WebView ذخیره می‌ماند). سپس این اکتیویتی
 * پرامپت را در کادر متن می‌ریزد، ارسال می‌کند، تا پایان پاسخ صبر می‌کند و HTML را برمی‌گرداند.
 */
public class DeepSeekActivity extends Activity {

    static final String EXTRA_PROMPT_FILE = "prompt_file";
    static final String EXTRA_ANSWER_FILE = "answer_file";
    static final String EXTRA_MODE = "mode";
    static final String RESULT_ERROR = "error";

    private static final String DEEPSEEK_URL = "https://chat.deepseek.com/";
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final long POLL_MS = 1500;
    private static final long QUIET_MS = 6000;
    private static final long WAIT_INPUT_MS = 15 * 60 * 1000;
    private static final long REPLY_TIMEOUT_MS = 25 * 60 * 1000;
    private static final String[] ERROR_PATTERNS = {
            "Something went wrong", "The server is busy", "server is busy",
            "Message is too long", "An error occurred"
    };

    private static final String JS_STATE =
            "(function(){try{"
                    + "var sels=['.ds-markdown.ds-assistant-message-main-content','.ds-message .ds-markdown','[class*=\"ds-markdown\"]','[class*=\"markdown\"]'];"
                    + "var nodes=[];for(var i=0;i<sels.length;i++){try{nodes=document.querySelectorAll(sels[i]);}catch(e){nodes=[];}if(nodes.length)break;}"
                    + "var last=nodes.length?nodes[nodes.length-1]:null;"
                    + "var text=last?(last.innerText||''):'';"
                    + "var code='';if(last){var pres=last.querySelectorAll('pre code, pre');for(var j=0;j<pres.length;j++){var t=pres[j].innerText||'';if(t.length>code.length)code=t;}}"
                    + "var stop=false;var btns=document.querySelectorAll('button,[role=\"button\"]');"
                    + "for(var k=0;k<btns.length;k++){var b=btns[k];var al=(b.getAttribute('aria-label')||'').toLowerCase();var r=b.getBoundingClientRect();if(r.width>0&&r.height>0&&al.indexOf('stop')>=0){stop=true;break;}}"
                    + "var ta=document.querySelector('textarea')||document.querySelector('[contenteditable=\"true\"]');"
                    + "var taVal=ta?((ta.value!==undefined&&ta.value!==null?ta.value:ta.innerText)||'').length:-1;"
                    + "var tail=document.body?(document.body.innerText||'').slice(-400):'';"
                    + "return JSON.stringify({count:nodes.length,len:text.length,codeLen:code.length,stop:stop,ta:!!ta,taVal:taVal,tail:tail});"
                    + "}catch(e){return JSON.stringify({count:0,len:0,codeLen:0,stop:false,ta:false,taVal:-1,tail:'ERR:'+e});}})()";

    private static final String JS_READ =
            "(function(){try{"
                    + "var sels=['.ds-markdown.ds-assistant-message-main-content','.ds-message .ds-markdown','[class*=\"ds-markdown\"]','[class*=\"markdown\"]'];"
                    + "var nodes=[];for(var i=0;i<sels.length;i++){try{nodes=document.querySelectorAll(sels[i]);}catch(e){nodes=[];}if(nodes.length)break;}"
                    + "var last=nodes.length?nodes[nodes.length-1]:null;"
                    + "var text=last?(last.innerText||''):'';"
                    + "var code='';if(last){var pres=last.querySelectorAll('pre code, pre');for(var j=0;j<pres.length;j++){var t=pres[j].innerText||'';if(t.length>code.length)code=t;}}"
                    + "return JSON.stringify({text:text,code:code});"
                    + "}catch(e){return JSON.stringify({text:'',code:''});}})()";

    private static final String JS_FILL =
            "(function(text){try{"
                    + "var ta=document.querySelector('textarea');"
                    + "if(ta){ta.focus();var setter=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,'value').set;setter.call(ta,text);ta.dispatchEvent(new Event('input',{bubbles:true}));ta.dispatchEvent(new Event('change',{bubbles:true}));return 'ok:'+ta.value.length;}"
                    + "var ce=document.querySelector('[contenteditable=\"true\"]');"
                    + "if(ce){ce.focus();ce.innerText=text;ce.dispatchEvent(new Event('input',{bubbles:true}));return 'ok:'+((ce.innerText||'').length);}"
                    + "return 'no-input';}catch(e){return 'error:'+e;}})";

    private static final String JS_SEND =
            "(function(){try{"
                    + "var sels=['div:has(> input[type=\"file\"]) ~ div [role=\"button\"].ds-button--filled','div:has(> input[type=\"file\"]) ~ * [role=\"button\"].ds-button--primary','[role=\"button\"].ds-button--primary.ds-button--filled','[role=\"button\"].ds-button--filled.ds-button--circle','button[type=\"submit\"]','[role=\"button\"].ds-button--primary'];"
                    + "for(var i=0;i<sels.length;i++){var els=[];try{els=document.querySelectorAll(sels[i]);}catch(e){continue;}"
                    + "for(var j=els.length-1;j>=0;j--){var el=els[j];var disabled=el.disabled||el.getAttribute('aria-disabled')==='true'||/ds-button--disabled/.test(el.className||'');var r=el.getBoundingClientRect();"
                    + "if(!disabled&&r.width>0&&r.height>0){el.click();return 'clicked';}}}"
                    + "var ta=document.querySelector('textarea')||document.querySelector('[contenteditable=\"true\"]');"
                    + "if(ta){ta.focus();var base={key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true,cancelable:true};"
                    + "ta.dispatchEvent(new KeyboardEvent('keydown',base));ta.dispatchEvent(new KeyboardEvent('keypress',base));ta.dispatchEvent(new KeyboardEvent('keyup',base));"
                    + "var form=ta.closest('form');if(form){try{form.requestSubmit();}catch(e){}}return 'enter';}"
                    + "return 'none';}catch(e){return 'error:'+e;}})()";

    private static final String JS_DISMISS =
            "(function(){try{var btns=document.querySelectorAll('button,[role=\"button\"]');"
                    + "for(var i=0;i<btns.length;i++){var t=btns[i].innerText||'';if(/Accept all cookies|Necessary cookies only/i.test(t)){btns[i].click();return 'clicked';}}"
                    + "return 'none';}catch(e){return 'none';}})()";

    private static final String JS_BLUR_HELPER =
            "(function(){try{var ta=document.querySelector('textarea');if(ta)ta.blur();return 'ok';}catch(e){return 'no';}})()";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView webView;
    private TextView statusView;
    private TextView titleView;
    private Button reloadButton;

    private String promptFile;
    private String answerFile;
    private String prompt;
    private boolean autoMode;
    private boolean loginReady;
    private boolean pageReady;
    private boolean cookiesHandled;
    private boolean sent;
    private boolean finishing;
    private boolean finished;
    private int sendRetries;
    private int pollCount;
    private long startedAt;
    private long sentAt;
    private long lastLen = -1;
    private long stableSince;

    private final Runnable poller = new Runnable() {
        @Override
        public void run() {
            if (finished || finishing) {
                return;
            }
            handler.postDelayed(this, POLL_MS);
            if (webView == null) {
                return;
            }
            pollCount++;
            webView.evaluateJavascript(JS_STATE, value -> {
                try {
                    handleState(value);
                } catch (Exception e) {
                    // یک خطای تجزیه نباید حلقه را متوقف کند.
                }
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_deepseek);

        titleView = findViewById(R.id.dsTitle);
        statusView = findViewById(R.id.dsStatus);
        reloadButton = findViewById(R.id.dsReload);
        Button closeButton = findViewById(R.id.dsClose);
        TextView footer = findViewById(R.id.footerLink);
        footer.setOnClickListener(v -> FileStore.openUrl(this, "https://github.com/MRAVLM"));
        webView = findViewById(R.id.dsWebView);

        Intent intent = getIntent();
        promptFile = intent.getStringExtra(EXTRA_PROMPT_FILE);
        answerFile = intent.getStringExtra(EXTRA_ANSWER_FILE);
        autoMode = "auto".equals(intent.getStringExtra(EXTRA_MODE)) && promptFile != null && answerFile != null;
        if (autoMode) {
            try {
                prompt = FileStore.readText(new File(promptFile));
            } catch (Exception e) {
                prompt = null;
            }
            if (prompt == null || prompt.trim().isEmpty()) {
                setErrorResult("فایل پرامپت خوانده نشد.");
                return;
            }
            titleView.setText("ساخت جزوه با دیپ‌سیک");
            setStatus("در حال بارگذاری chat.deepseek.com…");
        } else {
            titleView.setText("ورود به دیپ‌سیک");
            setStatus("لطفاً وارد حساب دیپ‌سیک شوید. پس از ورود، برگردید.");
        }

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
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportMultipleWindows(true);
        try {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        } catch (Exception ignored) {
        }

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                if (!autoMode) {
                    setStatus("صفحه بارگذاری شد. وارد حساب دیپ‌سیک شوید.");
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request == null ? null : request.getUrl());
            }

            // سازگاری با Android < 24 و فراخوانی‌های قدیمی‌تر.
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                Uri uri = null;
                try {
                    uri = Uri.parse(url);
                } catch (Exception ignored) {
                }
                return handleUrl(uri);
            }
        });
        // جلوگیری از بازشدن پنجره/تب جدید (که می‌تواند به مرورگر بیرونی پرتاب شود).
        webView.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                return false;
            }
        });
        webView.loadUrl(DEEPSEEK_URL);

        reloadButton.setOnClickListener(v -> reloadPage());
        closeButton.setOnClickListener(v -> {
            if (!autoMode) {
                setLoginResult();
            } else if (!sent || !finished) {
                setErrorResult("ساخت جزوه با دیپ‌سیک لغو شد.");
            }
        });

        startedAt = SystemClock.elapsedRealtime();
        handler.postDelayed(poller, 2000);
    }

    /** تصمیم‌گیری برای هر نشانی: وب داخل WebView می‌ماند؛ طرح‌های کاربرمحور بیرون می‌روند؛ بقیه بلوک می‌شوند. */
    private boolean handleUrl(Uri uri) {
        if (uri == null) {
            return true;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        // همهٔ نشانی‌های وب داخل خود WebView باز می‌شوند.
        if ("http".equals(scheme) || "https".equals(scheme)) {
            return false;
        }
        // طرح‌های رایج کاربرمحور به بیرون سپرده می‌شوند.
        if ("tel".equals(scheme) || "mailto".equals(scheme) || "sms".equals(scheme)) {
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                startActivity(intent);
            } catch (Exception ignored) {
            }
            return true;
        }
        // بقیه طرح‌ها بلوک می‌شوند تا اپ به بیرون پرتاب نشود.
        return true;
    }

    private void reloadPage() {
        if (webView == null) {
            return;
        }
        pageReady = false;
        if (autoMode) {
            sent = false;
            sendRetries = 0;
            lastLen = -1;
            stableSince = 0;
            sentAt = 0;
            startedAt = SystemClock.elapsedRealtime();
            setStatus("بارگذاری دوباره صفحه…");
        } else {
            setStatus("بارگذاری دوباره صفحه…");
        }
        webView.loadUrl(DEEPSEEK_URL);
    }

    private void setStatus(final String text) {
        handler.post(() -> {
            if (statusView != null && !finished) {
                statusView.setText(text);
            }
        });
    }

    private void handleState(String value) {
        if (finished || finishing || value == null || value.equals("null")) {
            return;
        }
        JSONObject state;
        try {
            Object parsed = new JSONTokener(value).nextValue();
            String json = parsed instanceof String ? (String) parsed : value;
            state = new JSONObject(json);
        } catch (Exception e) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean hasInput = state.optBoolean("ta", false);
        int len = state.optInt("len", 0);
        int taVal = state.optInt("taVal", -1);
        String tail = state.optString("tail", "");

        if (!autoMode) {
            loginReady = hasInput;
            if (!pageReady) {
                setStatus("در حال بارگذاری chat.deepseek.com…");
            } else if (hasInput) {
                setStatus("آماده است؛ وارد حساب شده‌اید. می‌توانید برگردید.");
            } else {
                setStatus("لطفاً وارد حساب دیپ‌سیک شوید (با ایمیل و رمز).");
            }
            return;
        }

        if (!cookiesHandled && hasInput) {
            cookiesHandled = true;
            try {
                webView.evaluateJavascript(JS_DISMISS, null);
            } catch (Exception ignored) {
            }
        }

        if (!sent) {
            if (!hasInput) {
                long waited = now - startedAt;
                setStatus("در انتظار کادر متن دیپ‌سیک… اگر وارد نشده‌اید، در همین صفحه وارد شوید ("
                        + (waited / 1000) + " ثانیه)");
                if (waited > WAIT_INPUT_MS) {
                    setErrorResult("کادر متن دیپ‌سیک پیدا نشد. ورود به حساب یا تغییر صفحه سایت را بررسی کنید.");
                }
                return;
            }
            fillAndSend();
            return;
        }

        if (now - startedAt > REPLY_TIMEOUT_MS) {
            setErrorResult("پاسخ دیپ‌سیک در زمان مجاز کامل نشد.");
            return;
        }

        if (state.optBoolean("stop", false)) {
            lastLen = -1;
            stableSince = 0;
            setStatus("دیپ‌سیک در حال نوشتن جزوه است… " + len + " کاراکتر");
            return;
        }

        if (len == 0) {
            long sinceSend = now - sentAt;
            if (sinceSend > 10000 && taVal > 0 && sendRetries < 2) {
                sendRetries++;
                setStatus("ارسال اول انجام نشد؛ ارسال دوباره…");
                sent = false;
                lastLen = -1;
                stableSince = 0;
                return;
            }
            if (sinceSend > 10000) {
                for (String pattern : ERROR_PATTERNS) {
                    if (tail.contains(pattern)) {
                        setErrorResult("دیپ‌سیک خطا داد: " + tail.substring(Math.max(0, tail.length() - 160)));
                        return;
                    }
                }
            }
            setStatus("پرامپت ارسال شد؛ در انتظار شروع پاسخ…");
            return;
        }

        if (len != lastLen) {
            lastLen = len;
            stableSince = now;
            setStatus("دیپ‌سیک در حال نوشتن جزوه است… " + len + " کاراکتر");
            return;
        }
        if (now - stableSince >= QUIET_MS) {
            readFinalAnswer();
        }
    }

    private void fillAndSend() {
        final String script = JS_FILL + "(" + JSONObject.quote(prompt) + ")";
        finishing = true; // تا پاسخ JS برسد از ارسال دوباره جلوگیری کن
        webView.evaluateJavascript(script, fillResult -> {
            finishing = false;
            if (finished) {
                return;
            }
            boolean ok = fillResult != null && fillResult.contains("ok:");
            if (!ok) {
                // ممکن است اتصال تازه باشد؛ یک بار بعد از مکث دوباره تلاش می‌شود.
                return;
            }
            try {
                webView.evaluateJavascript(JS_BLUR_HELPER, null);
            } catch (Exception ignored) {
            }
            webView.evaluateJavascript(JS_SEND, sendResult -> {
                if (finished) {
                    return;
                }
                sent = true;
                sentAt = SystemClock.elapsedRealtime();
                lastLen = -1;
                stableSince = 0;
                setStatus("پرامپت ارسال شد (" + prompt.length() + " کاراکتر)؛ در حال نوشتن جزوه…");
            });
        });
    }

    private void readFinalAnswer() {
        finishing = true;
        webView.evaluateJavascript(JS_READ, value -> {
            finishing = false;
            if (finished) {
                return;
            }
            String text = "";
            String code = "";
            try {
                Object parsed = new JSONTokener(value).nextValue();
                String json = parsed instanceof String ? (String) parsed : value;
                JSONObject obj = new JSONObject(json);
                text = obj.optString("text", "");
                code = obj.optString("code", "");
            } catch (Exception ignored) {
            }
            String answer = code.length() >= 200 && code.contains("<") ? code : text;
            if (answer == null || answer.trim().isEmpty()) {
                // اگر هنوز چیزی نیست، دوباره در دور بعدی امتحان کن.
                stableSince = SystemClock.elapsedRealtime();
                return;
            }
            finishWithAnswer(answer);
        });
    }

    private void finishWithAnswer(String answer) {
        if (finished) {
            return;
        }
        try {
            FileStore.writeText(new File(answerFile), answer);
        } catch (Exception e) {
            setErrorResult("ذخیره پاسخ دیپ‌سیک ناموفق بود: " + e.getMessage());
            return;
        }
        flushCookies();
        finished = true;
        handler.removeCallbacksAndMessages(null);
        Intent data = new Intent();
        data.putExtra(EXTRA_ANSWER_FILE, answerFile);
        setResult(RESULT_OK, data);
        finish();
    }

    private void setErrorResult(String message) {
        if (finished) {
            return;
        }
        finished = true;
        handler.removeCallbacksAndMessages(null);
        flushCookies();
        Intent data = new Intent();
        data.putExtra(RESULT_ERROR, message == null ? "خطای نامشخص" : message);
        setResult(RESULT_FIRST_USER, data);
        finish();
    }

    private void cancelResult() {
        if (finished) {
            return;
        }
        finished = true;
        handler.removeCallbacksAndMessages(null);
        flushCookies();
        setResult(RESULT_CANCELED);
        finish();
    }

    private void flushCookies() {
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {
        }
    }

    private void setLoginResult() {
        if (finished) {
            return;
        }
        finished = true;
        handler.removeCallbacksAndMessages(null);
        flushCookies();
        setResult(loginReady ? RESULT_OK : RESULT_CANCELED);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (autoMode) {
            setErrorResult("ساخت جزوه با دیپ‌سیک لغو شد.");
        } else {
            setLoginResult();
        }
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        flushCookies();
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.setWebViewClient(new WebViewClient());
                // جدا کردن از والد قبل از نابودی برای جلوگیری از کرش بومی.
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
