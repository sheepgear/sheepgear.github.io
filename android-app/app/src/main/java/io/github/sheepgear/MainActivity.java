package io.github.sheepgear;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.graphics.Color;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity implements SensorEventListener, LocationListener {

    private static final int REQ_LOCATION = 1001;
    private static final int REQ_FILE_CHOOSER = 1002;
    private static final String APP_URL = "https://appassets.androidplatform.net/index.html";
    private static final String REMOTE_BASE = "https://sheepgear.github.io";
    private static final String PREF_OTA = "sheepgear_ota";
    private static final long MIN_HTML_BYTES = 500_000L;
    private static final long AUTO_CHECK_INTERVAL_MS = 20 * 60 * 1000L; // 前后台切换至少间隔 20 分钟自动查一次

    private static final Pattern BUILD_META_RE =
            Pattern.compile("<meta\\s+name=\"build\"\\s+content=\"([0-9a-fA-F]{6,64})\"");
    private static final Pattern LASTMOD_META_RE =
            Pattern.compile("<meta\\s+name=\"last-modified\"\\s+content=\"([^\"]+)\"");

    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private SensorManager sensorManager;
    private Sensor pressureSensor;
    private LocationManager locationManager;

    private boolean sensorsWanted = false;
    private boolean sensorsActive = false;
    private long lastBaroPushMs = 0;

    private final AtomicBoolean otaChecking = new AtomicBoolean(false);
    private long lastAutoOtaCheckMs = 0;
    private long lastBackPressMs = 0L;
    private String bundledBuildHash = "";

    private GeolocationPermissions.Callback pendingGeoCallback;
    private String pendingGeoOrigin;
    private ValueCallback<Uri[]> filePathCallback;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().setStatusBarColor(Color.parseColor("#131B15"));
        getWindow().setNavigationBarColor(Color.parseColor("#131B15"));

        // 严禁通过 USB chrome://inspect 远程附加调试提取运行时 DOM 与内存源码
        WebView.setWebContentsDebuggingEnabled(false);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#131B15"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        setContentView(webView);

        // 防二次打包/改名换壳自检锁（校验应用包名、非调试态与数字签名证书）
        if (!verifyAppIntegrity()) {
            webView.loadDataWithBaseURL(null,
                    "<html><body style='margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#131B15;color:#EDE8DC;font-family:sans-serif;padding:24px;text-align:center'>"
                            + "<div><h3 style='color:#E09F3E'>⚠ 安装包完整性校验未通过</h3>"
                            + "<p style='opacity:.82;font-size:14px;line-height:1.7'>检测到当前 APK 被二次修改、重命名或使用了非官方重打包签名，安全保护锁已触发。<br>请从官方渠道获取正版 SHEEPGEAR。</p></div></body></html>",
                    "text/html", "UTF-8", null);
            return;
        }

        // 校验 APK 安装包版本：若用户覆盖安装了新版 APK，清理旧 OTA 缓存以优先采用新 APK 内置加密基底
        syncBundledApkVersion();

        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            pressureSensor = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE);
        }
        locationManager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setGeolocationEnabled(true);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setTextZoom(100); // 保持 SHEEPGEAR 820px 全景等比缩放与 --tx 字号精确一致

        final WebViewAssetLoader.AssetsPathHandler assetsHandler =
                new WebViewAssetLoader.AssetsPathHandler(this);
        final WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .setDomain("appassets.androidplatform.net")
                .addPathHandler("/", path -> {
                    if (path == null || path.isEmpty() || "index.html".equals(path)) {
                        try {
                            InputStream otaIn = openOtaHtmlStream();
                            if (otaIn != null) {
                                return new WebResourceResponse("text/html", "UTF-8", otaIn);
                            }
                        } catch (Exception ignored) {}
                        try {
                            InputStream bundledIn = openBundledHtmlStream();
                            if (bundledIn != null) {
                                return new WebResourceResponse("text/html", "UTF-8", bundledIn);
                            }
                        } catch (Exception ignored) {}
                        return assetsHandler.handle("index.html");
                    }
                    return assetsHandler.handle(path);
                })
                .build();

        webView.addJavascriptInterface(new SheepNativeBridge(), "SheepNative");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri == null) return false;
                String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
                if ("tel".equals(scheme) || "sms".equals(scheme) || "mailto".equals(scheme)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {}
                    return true;
                }
                String host = uri.getHost() != null ? uri.getHost() : "";
                if (("http".equals(scheme) || "https".equals(scheme)) && !"appassets.androidplatform.net".equals(host)) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (Exception ignored) {}
                    return true;
                }
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (hasFineLocationPermission()) {
                    callback.invoke(origin, true, false);
                } else {
                    pendingGeoOrigin = origin;
                    pendingGeoCallback = callback;
                    requestPermissions(new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                    }, REQ_LOCATION);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCb, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = filePathCb;
                try {
                    // 注意：安卓系统 MimeTypeMap 不识别 .pem / .gpx / .kmz 等专业扩展名（系统与微信常标为 application/octet-stream），
                    // 若直接调用 params.createIntent()，WebView 会将 accept=".pem,text/plain" 锁死为 text/plain，导致 .pem 文件在选择器中变灰无法点击！
                    // 因此仅纯图片上传限定 image/*，其余一律开启 ACTION_GET_CONTENT + CATEGORY_OPENABLE + */* 全类型放行。
                    boolean imageOnly = false;
                    if (params != null && params.getAcceptTypes() != null && params.getAcceptTypes().length == 1) {
                        String t0 = params.getAcceptTypes()[0];
                        imageOnly = t0 != null && t0.startsWith("image/");
                    }
                    Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType(imageOnly ? "image/*" : "*/*");
                    startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        // 0ms 秒开本机版本（优先已热更新的 ota/index.html，否则内置 assets/index.html），进山断网零等待
        webView.loadUrl(APP_URL);

        // 启动 2.2 秒后在后台静默检查线上是否有新版本（仅消耗 ~160B 读取 version.json）
        mainHandler.postDelayed(() -> checkAndDownloadOtaAsync(false), 2200L);
    }

    /* ---------------- 原生防逆向加密金库（SGV1 SHA-256 CTR 内存流式解密）+ 防二次打包签名自检 ---------------- */

    private static String expectedPkg() {
        // 动态还原 "io.github.sheepgear"，防 MT 管理器一键字符串替换绕过包名锁
        int[] codes = {105, 111, 46, 103, 105, 116, 104, 117, 98, 46, 115, 104, 101, 101, 112, 103, 101, 97, 114};
        char[] ch = new char[codes.length];
        for (int i = 0; i < codes.length; i++) ch[i] = (char) codes[i];
        return new String(ch);
    }

    private static String vaultSalt() {
        int[] codes = {50, 48, 50, 54, 45, 65, 57, 70, 52, 45, 55, 67, 50, 69, 45, 68, 49, 56, 66};
        char[] ch = new char[codes.length];
        for (int i = 0; i < codes.length; i++) ch[i] = (char) codes[i];
        return new String(ch);
    }

    private byte[] deriveNativeVaultKey() throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String seed = "SG-NATIVE-VAULT::" + getPackageName() + "::" + vaultSalt();
        return md.digest(seed.getBytes(StandardCharsets.UTF_8));
    }

    private boolean verifyAppIntegrity() {
        try {
            // 1. 包名锁：一旦被克隆改包名，直接拦截（且密钥派生亦自动失效）
            if (!expectedPkg().equals(getPackageName())) return false;
            // 2. 禁止二次注入 android:debuggable="true"
            if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) return false;
            // 3. X.509 签名证书校验：拦截 MT管理器 / NP管理器 / Apktool / Android Debug 测试签名证书
            Signature[] sigs = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                SigningInfo si = pi.signingInfo;
                if (si != null) {
                    sigs = si.hasMultipleSigners() ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
                }
            } else {
                @SuppressWarnings("deprecation")
                PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNATURES);
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0 || sigs[0] == null) return false;
            byte[] certBytes = sigs[0].toByteArray();
            String certSha256 = toHex(MessageDigest.getInstance("SHA-256").digest(certBytes));

            int pinResId = getResources().getIdentifier("expected_cert_sha256", "string", getPackageName());
            String pinned = pinResId != 0 ? getString(pinResId).trim().replace(":", "") : "";
            if (!pinned.isEmpty() && !pinned.equalsIgnoreCase(certSha256)) {
                return false;
            }

            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            X509Certificate cert = (X509Certificate) cf.generateCertificate(new ByteArrayInputStream(certBytes));
            String dn = cert.getSubjectX500Principal().getName().toUpperCase(Locale.ROOT);
            if (dn.contains("ANDROID DEBUG") || dn.contains("APKTOOL") || dn.contains("MT MANAGER")) {
                return false;
            }
            return dn.contains("SHEEPGEAR") || !pinned.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /** 内存流式解密输入流：磁盘/APK 内全程密文，仅在 WebView 读取时按 32B 块实时异或还原，零明文落盘 */
    private static final class SgCtrCipherInputStream extends InputStream {
        private final InputStream src;
        private final byte[] blockIn = new byte[52]; // 32B key + 16B iv + 4B counter
        private final MessageDigest sha;
        private byte[] ks = new byte[32];
        private int ksPos = 32;
        private int counter = 0;

        SgCtrCipherInputStream(InputStream raw, byte[] masterKey, byte[] iv) throws Exception {
            this.src = raw;
            this.sha = MessageDigest.getInstance("SHA-256");
            System.arraycopy(masterKey, 0, blockIn, 0, 32);
            System.arraycopy(iv, 0, blockIn, 32, 16);
        }

        private void nextKeystreamBlock() {
            blockIn[48] = (byte) ((counter >>> 24) & 0xff);
            blockIn[49] = (byte) ((counter >>> 16) & 0xff);
            blockIn[50] = (byte) ((counter >>> 8) & 0xff);
            blockIn[51] = (byte) (counter & 0xff);
            counter++;
            sha.reset();
            ks = sha.digest(blockIn);
            ksPos = 0;
        }

        @Override
        public int read() throws IOException {
            int b = src.read();
            if (b < 0) return -1;
            if (ksPos >= 32) nextKeystreamBlock();
            return (b ^ (ks[ksPos++] & 0xff)) & 0xff;
        }

        @Override
        public int read(byte[] buf, int off, int len) throws IOException {
            int n = src.read(buf, off, len);
            if (n <= 0) return n;
            for (int i = 0; i < n; i++) {
                if (ksPos >= 32) nextKeystreamBlock();
                buf[off + i] = (byte) (buf[off + i] ^ ks[ksPos++]);
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            src.close();
        }
    }

    private InputStream openSgDatStream(InputStream raw) throws Exception {
        byte[] hdr = new byte[20];
        int got = 0;
        while (got < 20) {
            int n = raw.read(hdr, got, 20 - got);
            if (n < 0) {
                raw.close();
                throw new IOException("Truncated SGV1 header");
            }
            got += n;
        }
        if (hdr[0] != 'S' || hdr[1] != 'G' || hdr[2] != 'V' || hdr[3] != '1') {
            raw.close();
            throw new IOException("Invalid SGV1 magic");
        }
        byte[] iv = new byte[16];
        System.arraycopy(hdr, 4, iv, 0, 16);
        return new SgCtrCipherInputStream(raw, deriveNativeVaultKey(), iv);
    }

    private InputStream openBundledHtmlStream() {
        try {
            return openSgDatStream(getAssets().open("sg.dat"));
        } catch (Exception ignored) {}
        try {
            return getAssets().open("index.html");
        } catch (Exception e) {
            return null;
        }
    }

    private InputStream openOtaHtmlStream() {
        File otaDat = getOtaVaultFile();
        if (otaDat.isFile() && otaDat.length() >= MIN_HTML_BYTES) {
            try {
                return openSgDatStream(new FileInputStream(otaDat));
            } catch (Exception ignored) {}
        }
        // 兼容升级前旧版遗留文件：读出后下次热更自动转为加密 ota.dat
        File legacy = new File(getOtaDir(), "index.html");
        if (legacy.isFile() && legacy.length() >= MIN_HTML_BYTES) {
            try {
                return new FileInputStream(legacy);
            } catch (Exception ignored) {}
        }
        return null;
    }

    /* ---------------- OTA 无线自动热更新引擎（SHA-256 防劫持校验 + 落盘全加密存储 + 同源零丢数据） ---------------- */

    private File getOtaDir() {
        File dir = new File(getFilesDir(), "ota");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private File getOtaVaultFile() {
        return new File(getOtaDir(), "ota.dat");
    }

    private boolean hasValidOtaFile() {
        File f = getOtaVaultFile();
        if (f.isFile() && f.length() >= MIN_HTML_BYTES) return true;
        File legacy = new File(getOtaDir(), "index.html");
        return legacy.isFile() && legacy.length() >= MIN_HTML_BYTES;
    }

    private void clearOtaFiles() {
        File f = getOtaVaultFile();
        if (f.exists()) f.delete();
        File legacy = new File(getOtaDir(), "index.html");
        if (legacy.exists()) legacy.delete();
    }

    private String readHeadSnippet(InputStream is, int maxBytes) {
        try {
            byte[] buf = new byte[maxBytes];
            int total = 0;
            while (total < maxBytes) {
                int n = is.read(buf, total, maxBytes - total);
                if (n <= 0) break;
                total += n;
            }
            return new String(buf, 0, total, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private String extractRegexGroup(Pattern pat, String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = pat.matcher(text);
        return m.find() ? (m.group(1) != null ? m.group(1).trim() : "") : "";
    }

    private void syncBundledApkVersion() {
        try (InputStream is = openBundledHtmlStream()) {
            if (is != null) {
                String head = readHeadSnippet(is, 2048);
                bundledBuildHash = extractRegexGroup(BUILD_META_RE, head);
            } else {
                bundledBuildHash = "";
            }
        } catch (Exception e) {
            bundledBuildHash = "";
        }
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            long curVer = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ? pi.getLongVersionCode() : pi.versionCode;
            SharedPreferences sp = getSharedPreferences(PREF_OTA, MODE_PRIVATE);
            long savedVer = sp.getLong("apk_ver", -1L);
            String savedBundled = sp.getString("bundled_build", "");
            if (savedVer != curVer || (!bundledBuildHash.isEmpty() && !bundledBuildHash.equals(savedBundled))) {
                clearOtaFiles();
                sp.edit()
                        .putLong("apk_ver", curVer)
                        .putString("bundled_build", bundledBuildHash)
                        .remove("ota_build")
                        .remove("ota_updated_at")
                        .apply();
            }
        } catch (Exception ignored) {}
    }

    private String getActiveBuildHash() {
        if (hasValidOtaFile()) {
            SharedPreferences sp = getSharedPreferences(PREF_OTA, MODE_PRIVATE);
            String b = sp.getString("ota_build", "");
            if (b != null && !b.isEmpty()) return b;
            try (InputStream is = openOtaHtmlStream()) {
                if (is != null) return extractRegexGroup(BUILD_META_RE, readHeadSnippet(is, 2048));
            } catch (Exception ignored) {}
        }
        return bundledBuildHash != null ? bundledBuildHash : "";
    }

    private boolean isNetworkConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private void notifyJsOtaEvent(final String status, final String build, final String updatedAt, final boolean manual) {
        mainHandler.post(() -> {
            if (webView == null) return;
            String bSafe = (build == null ? "" : build).replace("'", "");
            String uSafe = (updatedAt == null ? "" : updatedAt).replace("'", "");
            String sSafe = (status == null ? "" : status).replace("'", "");
            String js = "if(window.__onSheepOtaStatus)window.__onSheepOtaStatus('"
                    + sSafe + "','" + bSafe + "','" + uSafe + "'," + (manual ? "true" : "false") + ");";
            webView.evaluateJavascript(js, null);
        });
    }

    private void checkAndDownloadOtaAsync(final boolean manual) {
        if (!isNetworkConnected()) {
            if (manual) {
                mainHandler.post(() -> Toast.makeText(MainActivity.this,
                        "当前处于离线环境，正在运行本机完整离线版", Toast.LENGTH_SHORT).show());
                notifyJsOtaEvent("offline", getActiveBuildHash(), "", true);
            }
            return;
        }
        if (!otaChecking.compareAndSet(false, true)) {
            if (manual) {
                mainHandler.post(() -> Toast.makeText(MainActivity.this,
                        "正在后台检查更新…", Toast.LENGTH_SHORT).show());
            }
            return;
        }
        lastAutoOtaCheckMs = System.currentTimeMillis();
        if (manual) notifyJsOtaEvent("checking", getActiveBuildHash(), "", true);

        Thread worker = new Thread(() -> {
            HttpURLConnection conn = null;
            HttpURLConnection htmlConn = null;
            try {
                String remoteBuild = "";
                String remoteUpdatedAt = "";
                String remoteSha256 = "";

                // 1) 优先请求 160B 轻量级 version.json（几乎零流量）
                long minuteTick = System.currentTimeMillis() / 60000L;
                URL verUrl = new URL(REMOTE_BASE + "/version.json?t=" + minuteTick);
                conn = (HttpURLConnection) verUrl.openConnection();
                conn.setConnectTimeout(6000);
                conn.setReadTimeout(8000);
                conn.setUseCaches(false);
                conn.setRequestProperty("Cache-Control", "no-cache");

                int code = conn.getResponseCode();
                if (code == 200) {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (InputStream in = conn.getInputStream()) {
                        byte[] buf = new byte[1024];
                        int n;
                        while ((n = in.read(buf)) > 0 && bos.size() < 16384) bos.write(buf, 0, n);
                    }
                    JSONObject j = new JSONObject(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                    remoteBuild = j.optString("build", "").trim();
                    remoteUpdatedAt = j.optString("updatedAt", "").trim();
                    remoteSha256 = j.optString("sha256", "").trim();
                } else {
                    // 兼容尚未生成 version.json 的旧线上节点：仅读取远端 index.html 前 2KB 提取 <meta name="build">
                    conn.disconnect();
                    conn = (HttpURLConnection) new URL(REMOTE_BASE + "/index.html?t=" + minuteTick).openConnection();
                    conn.setConnectTimeout(6000);
                    conn.setReadTimeout(8000);
                    conn.setRequestProperty("Range", "bytes=0-2047");
                    conn.setRequestProperty("Cache-Control", "no-cache");
                    if (conn.getResponseCode() == 200 || conn.getResponseCode() == 206) {
                        try (InputStream in = conn.getInputStream()) {
                            String head = readHeadSnippet(in, 2048);
                            remoteBuild = extractRegexGroup(BUILD_META_RE, head);
                            remoteUpdatedAt = extractRegexGroup(LASTMOD_META_RE, head);
                        }
                    }
                }

                if (remoteBuild.isEmpty()) {
                    if (manual) {
                        mainHandler.post(() -> Toast.makeText(MainActivity.this,
                                "暂未获取到线上版本信息，请稍后再试", Toast.LENGTH_SHORT).show());
                        notifyJsOtaEvent("error", getActiveBuildHash(), "", true);
                    }
                    return;
                }

                String localBuild = getActiveBuildHash();
                if (remoteBuild.equalsIgnoreCase(localBuild)) {
                    if (manual) {
                        final String verNote = remoteUpdatedAt.isEmpty() ? localBuild : remoteUpdatedAt;
                        mainHandler.post(() -> Toast.makeText(MainActivity.this,
                                "✓ 已是最新版本（" + verNote + "）", Toast.LENGTH_SHORT).show());
                    }
                    notifyJsOtaEvent("up-to-date", localBuild, remoteUpdatedAt, manual);
                    return;
                }

                // 2) 检测到新版本：流式下载最新单文件并实时计算 SHA-256，防酒店认证 Wi-Fi 劫持或残缺包污染离线库
                notifyJsOtaEvent("downloading", remoteBuild, remoteUpdatedAt, manual);
                URL htmlUrl = new URL(REMOTE_BASE + "/index.html?b=" + remoteBuild);
                htmlConn = (HttpURLConnection) htmlUrl.openConnection();
                htmlConn.setConnectTimeout(10000);
                htmlConn.setReadTimeout(25000);
                htmlConn.setUseCaches(false);
                htmlConn.setRequestProperty("Cache-Control", "no-cache");
                if (htmlConn.getResponseCode() != 200) {
                    throw new RuntimeException("HTTP " + htmlConn.getResponseCode());
                }

                File tmpFile = new File(getOtaDir(), "ota.dat.tmp");
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                StringBuilder headCheck = new StringBuilder();
                long written = 0L;
                byte[] otaIv = new byte[16];
                new SecureRandom().nextBytes(otaIv);

                try (InputStream in = htmlConn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(tmpFile)) {
                    // 写入 SGV1 加密头 + 16B 随机 IV，随后边校验明文 SHA-256 边实时加密落盘，绝不留明文在手机存储
                    fos.write(new byte[]{'S', 'G', 'V', '1'});
                    fos.write(otaIv);
                    byte[] encBuf = new byte[16384];
                    byte[] plainBuf = new byte[16384];
                    byte[] blockIn = new byte[52];
                    System.arraycopy(deriveNativeVaultKey(), 0, blockIn, 0, 32);
                    System.arraycopy(otaIv, 0, blockIn, 32, 16);
                    MessageDigest ctrSha = MessageDigest.getInstance("SHA-256");
                    byte[] ks = new byte[32];
                    int ksPos = 32;
                    int counter = 0;

                    int n;
                    while ((n = in.read(plainBuf)) > 0) {
                        md.update(plainBuf, 0, n);
                        if (headCheck.length() < 2048) {
                            int take = Math.min(n, 2048 - headCheck.length());
                            headCheck.append(new String(plainBuf, 0, take, StandardCharsets.UTF_8));
                        }
                        for (int i = 0; i < n; i++) {
                            if (ksPos >= 32) {
                                blockIn[48] = (byte) ((counter >>> 24) & 0xff);
                                blockIn[49] = (byte) ((counter >>> 16) & 0xff);
                                blockIn[50] = (byte) ((counter >>> 8) & 0xff);
                                blockIn[51] = (byte) (counter & 0xff);
                                counter++;
                                ctrSha.reset();
                                ks = ctrSha.digest(blockIn);
                                ksPos = 0;
                            }
                            encBuf[i] = (byte) (plainBuf[i] ^ ks[ksPos++]);
                        }
                        fos.write(encBuf, 0, n);
                        written += n;
                    }
                    fos.getFD().sync();
                }

                String actualSha256 = toHex(md.digest());
                String dlBuild = extractRegexGroup(BUILD_META_RE, headCheck.toString());
                boolean shaOk = remoteSha256.isEmpty() || remoteSha256.equalsIgnoreCase(actualSha256);
                boolean headerOk = headCheck.indexOf("<!DOCTYPE html>") >= 0 && remoteBuild.equalsIgnoreCase(dlBuild);

                if (written < MIN_HTML_BYTES || !shaOk || !headerOk) {
                    tmpFile.delete();
                    throw new RuntimeException("完整性校验未通过");
                }

                File destFile = getOtaVaultFile();
                if (destFile.exists() && !destFile.delete()) {
                    // 覆盖兜底
                }
                if (!tmpFile.renameTo(destFile)) {
                    try (InputStream in = new FileInputStream(tmpFile);
                         FileOutputStream out = new FileOutputStream(destFile)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    tmpFile.delete();
                }
                File legacyPlain = new File(getOtaDir(), "index.html");
                if (legacyPlain.exists()) legacyPlain.delete();

                if (remoteUpdatedAt.isEmpty()) {
                    remoteUpdatedAt = extractRegexGroup(LASTMOD_META_RE, headCheck.toString());
                }
                getSharedPreferences(PREF_OTA, MODE_PRIVATE).edit()
                        .putString("ota_build", remoteBuild)
                        .putString("ota_updated_at", remoteUpdatedAt)
                        .putLong("ota_at_ms", System.currentTimeMillis())
                        .apply();

                notifyJsOtaEvent("ready", remoteBuild, remoteUpdatedAt, manual);
            } catch (Exception e) {
                if (manual) {
                    mainHandler.post(() -> Toast.makeText(MainActivity.this,
                            "更新检查未完成：" + e.getMessage(), Toast.LENGTH_SHORT).show());
                    notifyJsOtaEvent("error", getActiveBuildHash(), "", true);
                }
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                if (htmlConn != null) try { htmlConn.disconnect(); } catch (Exception ignored) {}
                otaChecking.set(false);
            }
        }, "sheepgear-ota");
        worker.setDaemon(true);
        worker.start();
    }

    private boolean hasFineLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressLint("MissingPermission")
    private void activateSensorsInternal() {
        if (sensorsActive) return;
        sensorsActive = true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (sensorManager != null && pressureSensor != null) {
            sensorManager.registerListener(this, pressureSensor, SensorManager.SENSOR_DELAY_UI);
        }
        if (locationManager != null && hasFineLocationPermission()) {
            try {
                if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper());
                }
            } catch (Exception ignored) {}
        }
    }

    private void deactivateSensorsInternal() {
        if (!sensorsActive) return;
        sensorsActive = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (sensorManager != null) {
            try { sensorManager.unregisterListener(this); } catch (Exception ignored) {}
        }
        if (locationManager != null) {
            try { locationManager.removeUpdates(this); } catch (Exception ignored) {}
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event == null || event.sensor == null || event.sensor.getType() != Sensor.TYPE_PRESSURE) return;
        long now = System.currentTimeMillis();
        if (now - lastBaroPushMs < 450) return;
        lastBaroPushMs = now;
        final float hPa = event.values[0];
        if (hPa > 200f && hPa < 1150f && webView != null) {
            final String js = String.format(Locale.US,
                    "if(window.__onSheepNativeBaro)window.__onSheepNativeBaro(%.2f);", hPa);
            webView.evaluateJavascript(js, null);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    @Override
    public void onLocationChanged(Location loc) {
        if (loc == null || webView == null) return;
        double lat = loc.getLatitude();
        double lng = loc.getLongitude();
        String altStr = loc.hasAltitude() ? String.format(Locale.US, "%.2f", loc.getAltitude()) : "null";
        float hAcc = loc.hasAccuracy() ? loc.getAccuracy() : -1f;
        float vAcc = -1f;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && loc.hasVerticalAccuracy()) {
            vAcc = loc.getVerticalAccuracyMeters();
        }
        float spd = loc.hasSpeed() ? loc.getSpeed() : -1f;
        float brg = loc.hasBearing() ? loc.getBearing() : -1f;
        int sats = -1;
        if (loc.getExtras() != null) {
            sats = loc.getExtras().getInt("satellites", -1);
        }
        final String js = String.format(Locale.US,
                "if(window.__onSheepNativeGps)window.__onSheepNativeGps(%.6f,%.6f,%s,%.1f,%.1f,%.2f,%.1f,%d,%d);",
                lat, lng, altStr, hAcc, vAcc, spd, brg, sats, loc.getTime());
        webView.evaluateJavascript(js, null);
    }

    @Override
    public void onProviderEnabled(String provider) {}

    @Override
    public void onProviderDisabled(String provider) {}

    @Override
    @Deprecated
    public void onStatusChanged(String provider, int status, Bundle extras) {}

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCATION) {
            boolean ok = hasFineLocationPermission();
            if (pendingGeoCallback != null) {
                pendingGeoCallback.invoke(pendingGeoOrigin, ok, false);
                pendingGeoCallback = null;
                pendingGeoOrigin = null;
            }
            if (ok && sensorsWanted) {
                deactivateSensorsInternal();
                activateSensorsInternal();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback != null) {
                Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                if (results != null && webView != null) {
                    for (Uri u : results) {
                        if (u != null && "file".equalsIgnoreCase(u.getScheme())) {
                            // 兼容部分国产 ROM 文件管理器返回 file:// 而非 content:// URI 的读取窗口
                            webView.getSettings().setAllowFileAccess(true);
                            mainHandler.postDelayed(() -> {
                                if (webView != null) webView.getSettings().setAllowFileAccess(false);
                            }, 5000L);
                            break;
                        }
                    }
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
        if (sensorsWanted) activateSensorsInternal();
        if (System.currentTimeMillis() - lastAutoOtaCheckMs > AUTO_CHECK_INTERVAL_MS) {
            mainHandler.postDelayed(() -> checkAndDownloadOtaAsync(false), 1500L);
        }
    }

    @Override
    protected void onPause() {
        deactivateSensorsInternal();
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        sensorsWanted = false;
        deactivateSensorsInternal();
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript(
                "(function(){" +
                "if(typeof altOpen!=='undefined'&&altOpen&&typeof closeAltimeter==='function'){closeAltimeter();return '1';}" +
                "var m=document.querySelector('.cfg.open');if(m&&typeof closeCfg==='function'){closeCfg(m);return '1';}" +
                "var cp=document.getElementById('cpOverlay');if(cp&&cp.style.display!=='none'&&typeof cpClose==='function'){cpClose();return '1';}" +
                "var pop=document.getElementById('cardCfgPop');if(pop&&pop.classList.contains('open')){pop.classList.remove('open');return '1';}" +
                "var bb=document.getElementById('wsBrandBox');if(bb&&bb.innerHTML){bb.innerHTML='';return '1';}" +
                "if(typeof wkSplit!=='undefined'&&!wkSplit&&typeof wkActive!=='undefined'&&wkActive!=='plan'&&typeof switchWorkspace==='function'){switchWorkspace('plan');return '1';}" +
                "return '0';})()",
                value -> {
                    if (!"\"1\"".equals(value)) {
                        if (webView != null && webView.canGoBack()) {
                            webView.goBack();
                        } else {
                            long now = System.currentTimeMillis();
                            if (now - lastBackPressMs < 2000L) {
                                finish();
                            } else {
                                lastBackPressMs = now;
                                Toast.makeText(MainActivity.this, "再滑动一次返回键退出 SHEEPGEAR", Toast.LENGTH_SHORT).show();
                            }
                        }
                    }
                });
            return;
        }
        super.onBackPressed();
    }

    public class SheepNativeBridge {
        @JavascriptInterface
        public boolean isNativeApp() {
            return true;
        }

        @JavascriptInterface
        public boolean hasBarometer() {
            return pressureSensor != null;
        }

        @JavascriptInterface
        public String getOtaInfoJson() {
            try {
                SharedPreferences sp = getSharedPreferences(PREF_OTA, MODE_PRIVATE);
                boolean hasOta = hasValidOtaFile();
                JSONObject j = new JSONObject();
                j.put("activeBuild", getActiveBuildHash());
                j.put("bundledBuild", bundledBuildHash == null ? "" : bundledBuildHash);
                j.put("hasOta", hasOta);
                j.put("updatedAt", sp.getString("ota_updated_at", ""));
                return j.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void checkHotUpdate(boolean manual) {
            checkAndDownloadOtaAsync(manual);
        }

        @JavascriptInterface
        public void applyHotUpdateNow() {
            mainHandler.post(() -> {
                if (webView != null) {
                    webView.loadUrl(APP_URL);
                }
            });
        }

        @JavascriptInterface
        public void resetToBundled() {
            mainHandler.post(() -> {
                clearOtaFiles();
                getSharedPreferences(PREF_OTA, MODE_PRIVATE).edit()
                        .remove("ota_build")
                        .remove("ota_updated_at")
                        .apply();
                Toast.makeText(MainActivity.this, "已恢复至安装包内置基底版本", Toast.LENGTH_SHORT).show();
                if (webView != null) webView.loadUrl(APP_URL);
            });
        }

        @JavascriptInterface
        public void startNativeSensors() {
            mainHandler.post(() -> {
                sensorsWanted = true;
                if (!hasFineLocationPermission()) {
                    requestPermissions(new String[]{
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                    }, REQ_LOCATION);
                }
                activateSensorsInternal();
            });
        }

        @JavascriptInterface
        public void stopNativeSensors() {
            mainHandler.post(() -> {
                sensorsWanted = false;
                deactivateSensorsInternal();
            });
        }

        @JavascriptInterface
        public boolean saveDataFile(String fileName, String mimeType, String base64Data) {
            try {
                byte[] bytes = Base64.decode(base64Data, Base64.DEFAULT);
                String safeName = (fileName == null || fileName.trim().isEmpty())
                        ? ("SHEEPGEAR-" + System.currentTimeMillis())
                        : fileName.replaceAll("[\\\\/:*?\"<>|]", "_");
                String safeMime = (mimeType == null || mimeType.trim().isEmpty())
                        ? "application/octet-stream" : mimeType;

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, safeName);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, safeMime);
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                    ContentResolver resolver = getContentResolver();
                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) return false;
                    try (OutputStream os = resolver.openOutputStream(uri)) {
                        if (os == null) return false;
                        os.write(bytes);
                    }
                    values.clear();
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(uri, values, null, null);
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(bytes);
                    }
                }
                mainHandler.post(() -> Toast.makeText(MainActivity.this,
                        "✓ 已保存到手机 Download 目录：" + safeName, Toast.LENGTH_LONG).show());
                return true;
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(MainActivity.this,
                        "保存失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
                return false;
            }
        }
    }
}
