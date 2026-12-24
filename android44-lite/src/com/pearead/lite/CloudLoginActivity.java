package com.pearead.lite;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 网盘官方授权（Android 4.4 低配轻量版）。
 *
 * <p>4.4 内置 WebView 是 Chromium 33 引擎，无法解析现代 OAuth 登录页的 ES6+ 脚本与
 * 新版 TLS/HTTP2 站点，整页加载还会占满单核 CPU 与 970MB 内存。因此这里默认不创建
 * WebView：主路径是「粘贴授权凭据 + 原生 HTTPS 验证」，零网页资源占用；只有用户主动
 * 点「打开官方网页」时才按需创建一个轻量 WebView，拦截字体/媒体/统计/广告资源，
 * 仅保留登录必需的官方域名脚本与验证码图片。
 *
 * <p>不使用 JS Bridge、不伪造客户端包名；凭据仅经 Activity result 返回并由 SyncBackend 持久化。
 */
public final class CloudLoginActivity extends Activity {
    private static final String MOBILE_AGENT = "Mozilla/5.0 (Linux; Android 10; K) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";
    private static final String DESKTOP_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36";
    private static WebResourceResponse empty() {
        return new WebResourceResponse("text/plain", "UTF-8",
                new ByteArrayInputStream(new byte[0]));
    }

    private WebView web;
    private FrameLayout content;
    private View nativePanel;
    private TextView statusView;
    private EditText tokenInput, accountInput, passwordInput;
    private String provider, weiyunCode = "", quarkPage = "", lastCandidate = "";
    private QuarkCloudDrive quark;
    private Intent quarkAuthorizationIntent;
    private final Map<WebView, String> popupOrigins = new WeakHashMap<WebView, String>();
    private boolean completed, pollBusy, webMode;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (completed || !webMode) return;
            capture();
            pollRemote();
            handler.postDelayed(this, 3000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("");
        Intent intent = getIntent();
        provider = intent.getStringExtra("provider");
        if (provider == null) provider = "";
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.BG[0]);

        root.addView(InkUI.pageHeader(this, heading(provider)));

        statusView = new TextView(this);
        statusView.setTextColor(Theme.TEXT[0]);
        InkUI.setSp(statusView, 14);
        statusView.setPadding(dp(16), dp(4), dp(16), dp(6));
        root.addView(statusView);

        nativePanel = buildNativePanel();
        root.addView(nativePanel, new LinearLayout.LayoutParams(-1, 0, 1f));

        content = new FrameLayout(this);
        content.setVisibility(View.GONE);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        InkUI.apply(root);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);

        if (!SyncBackend.isCloud(provider)) {
            finish();
            return;
        }
    }

    private ScrollView buildNativePanel() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(4), dp(16), dp(20));

        boolean tianyi = "tianyi".equals(provider);
        if (tianyi) {
            TextView tip = new TextView(this);
            tip.setText("天翼账号密码登录");
            InkUI.setSp(tip, 17);
            tip.setTextColor(Theme.TEXT[0]);
            box.addView(tip, rowParams(dp(8)));

            TextView label = new TextView(this);
            label.setText("天翼账号（手机号 / 邮箱）");
            InkUI.setSp(label, 13);
            label.setTextColor(Theme.TEXT[0]);
            box.addView(label, rowParams(dp(10)));

            accountInput = new EditText(this);
            accountInput.setHint("手机号或邮箱");
            accountInput.setSingleLine(true);
            accountInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
            accountInput.setTextColor(Theme.TEXT[0]);
            accountInput.setHintTextColor(Theme.HINT[0]);
            accountInput.setBackgroundDrawable(InkUI.border());
            InkUI.setSp(accountInput, 15);
            box.addView(accountInput, rowParams(dp(2)));

            TextView pwdLabel = new TextView(this);
            pwdLabel.setText("天翼密码");
            InkUI.setSp(pwdLabel, 13);
            pwdLabel.setTextColor(Theme.TEXT[0]);
            box.addView(pwdLabel, rowParams(dp(8)));

            passwordInput = new EditText(this);
            passwordInput.setHint("天翼账号密码");
            passwordInput.setSingleLine(true);
            passwordInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            passwordInput.setTextColor(Theme.TEXT[0]);
            passwordInput.setHintTextColor(Theme.HINT[0]);
            passwordInput.setBackgroundDrawable(InkUI.border());
            InkUI.setSp(passwordInput, 15);
            box.addView(passwordInput, rowParams(dp(2)));

            box.addView(action("登录并验证", new View.OnClickListener() {
                @Override public void onClick(View v) { loginTianyi(); }
            }), rowParams(dp(10)));
        }

        TextView tip = new TextView(this);
        tip.setText("粘贴授权凭据");
        InkUI.setSp(tip, 17);
        tip.setTextColor(Theme.TEXT[0]);
        box.addView(tip, rowParams(dp(18)));

        TextView fieldLabel = new TextView(this);
        fieldLabel.setText("授权凭据");
        InkUI.setSp(fieldLabel, 13);
        fieldLabel.setTextColor(Theme.TEXT[0]);
        box.addView(fieldLabel, rowParams(dp(10)));

        tokenInput = new EditText(this);
        tokenInput.setHint("授权凭据");
        tokenInput.setTextColor(Theme.TEXT[0]);
        tokenInput.setHintTextColor(Theme.HINT[0]);
        tokenInput.setBackgroundDrawable(InkUI.border());
        tokenInput.setGravity(Gravity.TOP | Gravity.LEFT);
        tokenInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        tokenInput.setMinLines(3);
        tokenInput.setMaxLines(6);
        InkUI.setSp(tokenInput, 14);
        box.addView(tokenInput, rowParams(dp(2)));

        box.addView(action("验证并登录", new View.OnClickListener() {
            @Override public void onClick(View v) {
                verifyManual(tokenInput.getText().toString());
            }
        }), rowParams(dp(10)));

        TextView divider = new TextView(this);
        divider.setText("打开官方网页");
        InkUI.setSp(divider, 17);
        divider.setTextColor(Theme.TEXT[0]);
        box.addView(divider, rowParams(dp(18)));

        box.addView(action("打开官方网页", new View.OnClickListener() {
            @Override public void onClick(View v) { openWebMode(); }
        }), rowParams(dp(10)));

        scroll.addView(box, new ScrollView.LayoutParams(-1, -1));
        return scroll;
    }

    private static String heading(String provider) {
        if ("weiyun".equals(provider)) return "腾讯微云授权";
        if ("ali".equals(provider)) return "阿里云盘登录";
        if ("quark".equals(provider)) return "夸克网盘授权";
        if ("tianyi".equals(provider)) return "天翼云盘登录";
        if ("mobile139".equals(provider)) return "中国移动云盘登录";
        return "网盘登录";
    }

    private TextView action(String label, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextColor(Theme.TEXT[0]);
        b.setBackgroundDrawable(InkUI.outlinePill());
        b.setGravity(Gravity.CENTER);
        InkUI.setSp(b, 16);
        b.setPadding(dp(12), dp(11), dp(12), dp(11));
        b.setFocusable(false);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams rowParams(int top) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(top), 0, 0);
        return lp;
    }

    private void setStatus(String text) {
        if (!completed && statusView != null) statusView.setText(text);
    }

    /** 天翼云盘原生账号密码登录：零 WebView，成功后按标准凭据流程验证同步目录。 */
    private void loginTianyi() {
        if (accountInput == null || passwordInput == null) return;
        final String account = accountInput.getText().toString().trim();
        final String pwd = passwordInput.getText().toString();
        if (account.isEmpty() || pwd.isEmpty()) {
            toast("请输入天翼账号和密码");
            return;
        }
        setStatus("正在通过天翼官方 HTTPS 接口登录…");
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    JSONObject credential = TianyiLogin.login(account, pwd);
                    CloudDrive drive = new TianyiCloudDrive(credential.toString());
                    drive.authenticate(false);
                    drive.prepare(CloudDrive.DEFAULT_SYNC_FOLDER_NAME);
                    drive.entries();
                    final String token = drive.credentials.toString();
                    handler.post(new Runnable() {
                        @Override public void run() { finishToken(token); }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override public void run() {
                            setStatus("天翼登录失败：" + CloudNet.safeError(e));
                        }
                    });
                }
            }
        });
    }


    /** 原生 HTTPS 验证：凭据正确且同步目录可用后才回传给 WebDavActivity 保存。 */
    private void verifyManual(final String raw) {
        final String text = raw == null ? "" : raw.trim();
        if (text.length() == 0) {
            toast("请输入授权凭据");
            return;
        }
        setStatus("正在验证授权凭据…");
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    String credential = normalize(text);
                    CloudDrive drive = driveFor(credential);
                    drive.authenticate(false);
                    drive.prepare(CloudDrive.DEFAULT_SYNC_FOLDER_NAME);
                    drive.entries();
                    final String token = drive.credentials.toString();
                    handler.post(new Runnable() {
                        @Override public void run() { finishToken(token); }
                    });
                } catch (final Exception e) {
                    handler.post(new Runnable() {
                        @Override public void run() {
                            setStatus("验证失败：" + CloudNet.safeError(e));
                        }
                    });
                }
            }
        });
    }

    private String normalize(String text) throws Exception {
        if (text.startsWith("http://") || text.startsWith("https://")) {
            Uri u = Uri.parse(text);
            String value = firstNonEmpty(u.getQueryParameter("accessToken"),
                    u.getQueryParameter("token"), u.getQueryParameter("code"));
            if (value != null) text = value;
        }
        if (text.startsWith("{")) {
            JSONObject parsed = new JSONObject(text);
            if (parsed.has("access_token") || "weiyun".equals(provider)
                    || parsed.has("password")) return parsed.toString();
            throw new Exception("凭据 JSON 缺少 access_token");
        }
        if ("weiyun".equals(provider)) return text;
        return CloudDrive.obj("access_token", text).toString();
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && v.trim().length() > 0) return v.trim();
        }
        return null;
    }

    private CloudDrive driveFor(String credential) throws Exception {
        if ("weiyun".equals(provider)) return new WeiyunCloudDrive(credential);
        if ("ali".equals(provider)) return new AliCloudDrive(credential);
        if ("quark".equals(provider)) return new QuarkCloudDrive(credential);
        if ("tianyi".equals(provider)) return new TianyiCloudDrive(credential);
        if ("mobile139".equals(provider)) return new MobileCloudDrive(credential);
        throw new Exception("不支持的网盘类型");
    }

    private void openWebMode() {
        if (webMode) return;
        webMode = true;
        nativePanel.setVisibility(View.GONE);
        content.setVisibility(View.VISIBLE);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(6), dp(12), dp(6));
        bar.addView(action("检查登录状态", new View.OnClickListener() {
            @Override public void onClick(View v) {
                capture();
                pollRemote();
            }
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        bar.addView(action("改用粘贴凭据", new View.OnClickListener() {
            @Override public void onClick(View v) { backToNative(); }
        }), new LinearLayout.LayoutParams(0, -2, 1f));
        content.addView(bar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        web = makeWeb();
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(-1, -1, Gravity.TOP);
        wlp.topMargin = dp(58);
        content.addView(web, wlp);
        CookieManager.getInstance().setAcceptCookie(true);

        if ("quark".equals(provider)) {
            setStatus("正在读取夸克授权入口…");
            worker.execute(new Runnable() {
                @Override public void run() {
                    try {
                        quark = new QuarkCloudDrive("{}");
                        JSONObject start = quark.beginLogin();
                        quarkPage = start.getString("page_code");
                        handler.post(new Runnable() {
                            @Override public void run() {
                                if (!completed && webMode) web.loadUrl(start.optString("url"));
                            }
                        });
                    } catch (final Exception e) {
                        handler.post(new Runnable() {
                            @Override public void run() {
                                toast("授权入口暂不可用");
                                setStatus("授权入口暂不可用");
                            }
                        });
                    }
                }
            });
        } else if ("weiyun".equals(provider)) {
            weiyunCode = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            loadWeiyunAuthorization();
        } else if ("ali".equals(provider)) {
            web.loadUrl("https://www.alipan.com/sign/in");
        } else if ("tianyi".equals(provider)) {
            web.loadUrl("https://api.cloud.189.cn/open/oauth2/ssoH5.action?redirectURL="
                    + "https%3A%2F%2Fh5.cloud.189.cn%2Fmain.html");
        } else if ("mobile139".equals(provider)) {
            web.loadUrl("https://yun.139.com/w/");
        }
        handler.postDelayed(poll, 1200);
    }

    private void backToNative() {
        handler.removeCallbacks(poll);
        if (content != null) {
            for (int i = 0; i < content.getChildCount(); i++) {
                View v = content.getChildAt(i);
                if (v instanceof WebView) {
                    ((WebView) v).stopLoading();
                    ((WebView) v).destroy();
                }
            }
            content.removeAllViews();
        }
        web = null;
        webMode = false;
        content.setVisibility(View.GONE);
        nativePanel.setVisibility(View.VISIBLE);
        setStatus("已切换为粘贴凭据方式");
    }

    private void loadWeiyunAuthorization() {
        web.getSettings().setUserAgentString(DESKTOP_AGENT);
        web.loadUrl("https://www.weiyun.com/authorize/token?code=" + weiyunCode);
    }

    private WebView makeWeb() {
        WebView view = new WebView(this);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(false);
        settings.setGeolocationEnabled(false);
        settings.setSavePassword(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportMultipleWindows(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        // 4.4 默认 UA 过旧会被新站点直接拒绝，伪装成现代移动端 Chrome 以通过 UA 检测。
        settings.setUserAgentString("mobile139".equals(provider) || "ali".equals(provider)
                ? MOBILE_AGENT : DESKTOP_AGENT);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView current, String address) {
                Uri uri = Uri.parse(address);
                if ("https".equalsIgnoreCase(uri.getScheme())) return false;
                return handoff(current, uri);
            }
            @Override public void onPageStarted(WebView current, String url, android.graphics.Bitmap favicon) {
                setStatus("正在加载…");
            }
            @Override public void onPageFinished(WebView current, String url) {
                setStatus("页面已加载");
                if (!completed) captureFrom(current);
            }
            @Override public void onReceivedError(WebView current, int code, String description,
                                                  String failingUrl) {
                setStatus("网页加载失败（" + description + "）");
            }
            @Override public void onReceivedSslError(WebView current, SslErrorHandler handler,
                                                     SslError error) {
                handler.cancel();
                setStatus("证书校验未通过");
            }
            @Override public WebResourceResponse shouldInterceptRequest(
                    WebView current, String url) {
                return lightweight(url);
            }
        });
        view.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onCreateWindow(WebView source, boolean dialog,
                                                    boolean gesture, android.os.Message result) {
                if (!gesture) return false;
                WebView child = makeWeb();
                child.getSettings().setUserAgentString(source.getSettings().getUserAgentString());
                String opener = source.getUrl() == null ? null : Uri.parse(source.getUrl()).getHost();
                if (official(opener, "weiyun.com", "qq.com", "quark.cn", "alipan.com", "aliyundrive.com")) {
                    popupOrigins.put(child, opener);
                }
                FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(-1, -1, Gravity.TOP);
                clp.topMargin = dp(58);
                content.addView(child, clp);
                web = child;
                ((WebView.WebViewTransport) result.obj).setWebView(child);
                result.sendToTarget();
                return true;
            }
            @Override public void onCloseWindow(WebView child) {
                content.removeView(child);
                child.destroy();
                if (web == child) {
                    for (int i = content.getChildCount() - 1; i >= 0; i--) {
                        View v = content.getChildAt(i);
                        if (v instanceof WebView) { web = (WebView) v; break; }
                    }
                }
            }
        });
        return view;
    }

    private static final String[] BLOCK_WORDS = {
            "google-analytics", "googletagmanager", "doubleclick", "gstatic.com",
            "googleapis.com", "umeng.com", "bdstatic.com", "cnzz.com", "51.la",
            "sentry", "bugly", "hm.gif", "beacon", "analytics", "adservice",
            "metric", "/log?", "track?"
    };
    private static final String BLOCK_EXT = "\\.(?:woff2?|ttf|otf|eot|mp4|mp3|webm|ogg|avi|mov|swf|flv)(?:\\?.*|$)";

    /** 轻量拦截：只放行官方域名与必需资源，字体/媒体/统计/广告全部返回空响应。 */
    private WebResourceResponse lightweight(String url) {
        Uri u = Uri.parse(url);
        String scheme = u.getScheme();
        if (scheme == null || (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme))) {
            return empty();
        }
        String host = u.getHost();
        if (host == null) return empty();
        String lower = url.toLowerCase(Locale.US);
        if (lower.matches(".*" + BLOCK_EXT)) return empty();
        for (String word : BLOCK_WORDS) {
            if (lower.contains(word)) return empty();
        }
        // 非官方域名全部拦截；官方域名保留登录二维码/验证码图片，字体/媒体/统计已在前置条件拦截。
        if (!official(host, allowedRoots())) return empty();
        return null;
    }

    private String[] allowedRoots() {
        if ("weiyun".equals(provider)) return new String[]{"weiyun.com", "qq.com", "wechat.com", "tencent.com"};
        if ("ali".equals(provider)) return new String[]{"alipan.com", "aliyundrive.com", "aliyun.com", "aliyuncs.com", "taobao.com", "alibaba.com"};
        if ("quark".equals(provider)) return new String[]{"quark.cn", "quark.sm.cn", "uc.cn", "ucweb.com"};
        if ("tianyi".equals(provider)) return new String[]{"189.cn"};
        if ("mobile139".equals(provider)) return new String[]{"139.com", "10086.cn"};
        return new String[0];
    }

    private static boolean official(String host, String... roots) {
        if (host == null) return false;
        for (String root : roots) {
            if (host.equals(root) || host.endsWith("." + root)) return true;
        }
        return false;
    }

    private boolean handoff(WebView current, Uri uri) {
        if ("quark".equals(provider) && quarkAuthorizationIntent != null) return true;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
        String host = current.getUrl() == null ? null : Uri.parse(current.getUrl()).getHost();
        if (host == null) host = popupOrigins.get(current);
        if (!official(host, "weiyun.com", "qq.com", "quark.cn", "alipan.com", "aliyundrive.com")) {
            return true;
        }
        List<String> schemes = new ArrayList<String>();
        schemes.add("intent"); schemes.add("quark"); schemes.add("uclink");
        schemes.add("qklink"); schemes.add("ucweb"); schemes.add("mqq");
        schemes.add("mqqapi"); schemes.add("mqqopensdkapi"); schemes.add("wtloginmqq");
        schemes.add("weixin"); schemes.add("alipans"); schemes.add("aliyundrive");
        if (!schemes.contains(scheme)) return true;
        try {
            Intent out = "intent".equals(scheme)
                    ? Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
                    : new Intent(Intent.ACTION_VIEW, uri);
            out.setComponent(null);
            out.setSelector(null);
            out.setFlags(0);
            out.addCategory(Intent.CATEGORY_BROWSABLE);
            String target = out.getPackage();
            if (target != null && !(target.equals("com.tencent.mm")
                    || target.equals("com.tencent.mobileqq")
                    || target.equals("com.quark.browser")
                    || target.equals("com.quark.clouddrive")
                    || target.startsWith("com.alicloud.")
                    || target.startsWith("com.aliyun."))) return true;
            if (schemes.contains("uclink") || schemes.contains("qklink")
                    || schemes.contains("ucweb") || "quark".equals(scheme)) {
                out.setPackage("com.quark.browser");
            }
            if ("weixin".equals(scheme)) out.setPackage("com.tencent.mm");
            if (schemes.contains("mqq") || schemes.contains("mqqapi")
                    || schemes.contains("mqqopensdkapi") || "wtloginmqq".equals(scheme)) {
                out.setPackage("com.tencent.mobileqq");
            }
            startActivity(out);
            if ("quark".equals(provider)) quarkAuthorizationIntent = out;
        } catch (Exception ignored) {
            toast("未能拉起官方客户端");
        }
        return true;
    }

    private void capture() {
        if (!completed && web != null) captureFrom(web);
    }

    private void captureFrom(final WebView current) {
        if (completed || current.getUrl() == null) return;
        final Uri uri = Uri.parse(current.getUrl());
        if (!"https".equalsIgnoreCase(uri.getScheme())) return;
        if ("ali".equals(provider) && "www.alipan.com".equals(uri.getHost())) {
            current.evaluateJavascript(
                    "(function(){try{return sessionStorage.getItem('token')"
                            + "||localStorage.getItem('token')||'';}catch(e){return '';}})()",
                    new ValueCallback<String>() {
                        @Override public void onReceiveValue(String raw) {
                            try {
                                Object value = new JSONTokener(raw).nextValue();
                                if (!(value instanceof String)) return;
                                JSONObject token = new JSONObject((String) value);
                                if (!token.optString("access_token").isEmpty()) {
                                    finishToken(token.toString());
                                }
                            } catch (Exception ignored) {}
                        }
                    });
        }
        if ("tianyi".equals(provider) && "h5.cloud.189.cn".equals(uri.getHost())) {
            String query = uri.getQueryParameter("accessToken");
            if (query != null && query.length() > 0) verifyCandidate(query);
            current.evaluateJavascript(
                    "(function(){try{var t=localStorage.getItem('accessToken')||'';"
                            + "try{var p=JSON.parse(t);if(typeof p==='string')t=p;}catch(e){}"
                            + "return t;}catch(e){return '';}})()",
                    new ValueCallback<String>() {
                        @Override public void onReceiveValue(String raw) {
                            try {
                                Object value = new JSONTokener(raw).nextValue();
                                if (value instanceof String && ((String) value).length() > 0) {
                                    verifyCandidate((String) value);
                                }
                            } catch (Exception ignored) {}
                        }
                    });
        }
        if ("mobile139".equals(provider) && official(uri.getHost(), "yun.139.com")) {
            String cookies = CookieManager.getInstance().getCookie(current.getUrl());
            if (cookies != null) {
                for (String entry : cookies.split(";")) {
                    int at = entry.indexOf('=');
                    if (at < 0 || !"authorization".equals(entry.substring(0, at).trim())) continue;
                    String candidate = Uri.decode(entry.substring(at + 1).trim());
                    if (candidate.startsWith("Basic ")) verifyCandidate(candidate);
                }
            }
        }
    }

    private synchronized void verifyCandidate(final String value) {
        if (completed || value.equals(lastCandidate) || value.length() > 32768) return;
        lastCandidate = value;
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    CloudDrive drive = "tianyi".equals(provider)
                            ? new TianyiCloudDrive(value) : new MobileCloudDrive(value);
                    drive.authenticate(false);
                    if (drive instanceof TianyiCloudDrive) ((TianyiCloudDrive) drive).listFolder("-11");
                    else ((MobileCloudDrive) drive).listFolder("/");
                    final String token = drive.credentials.toString();
                    handler.post(new Runnable() {
                        @Override public void run() { finishToken(token); }
                    });
                } catch (Exception ignored) {
                    synchronized (CloudLoginActivity.this) { lastCandidate = ""; }
                }
            }
        });
    }

    private void pollRemote() {
        if (completed || pollBusy) return;
        if ("quark".equals(provider) && quark != null && quarkPage.length() > 0) {
            pollBusy = true;
            worker.execute(new Runnable() {
                @Override public void run() {
                    try {
                        if (quark.pollLogin(quarkPage)) {
                            final String token = quark.credentials.toString();
                            handler.post(new Runnable() {
                                @Override public void run() { finishToken(token); }
                            });
                        }
                    } catch (Exception ignored) {
                    } finally { pollBusy = false; }
                }
            });
        }
        if ("weiyun".equals(provider) && weiyunCode.length() > 0) {
            pollBusy = true;
            worker.execute(new Runnable() {
                @Override public void run() {
                    try {
                        CloudNet.Response response = CloudNet.request("POST",
                                "https://www.weiyun.com/api/v3/mcp/token/code",
                                CloudNet.headers("Content-Type", "application/json"),
                                CloudDrive.bytes(CloudDrive.obj("code", weiyunCode).toString()),
                                65536);
                        final String token = new JSONObject(response.text()).optString("token", "");
                        if (token.length() > 0) {
                            handler.post(new Runnable() {
                                @Override public void run() { finishToken(token); }
                            });
                        }
                    } catch (Exception ignored) {
                    } finally { pollBusy = false; }
                }
            });
        }
    }

    private void toast(String text) {
        if (!completed) Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private void finishToken(String token) {
        if (completed) return;
        completed = true;
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            try {
                CookieManager.getInstance().flush();
            } catch (Throwable ignored) {
            }
        }
        setResult(RESULT_OK, new Intent().putExtra("token", token));
        finish();
    }

    @Override protected void onDestroy() {
        completed = true;
        handler.removeCallbacks(poll);
        worker.shutdownNow();
        if (content != null) {
            for (int i = 0; i < content.getChildCount(); i++) {
                View v = content.getChildAt(i);
                if (v instanceof WebView) {
                    ((WebView) v).stopLoading();
                    ((WebView) v).destroy();
                }
            }
        }
        web = null;
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
