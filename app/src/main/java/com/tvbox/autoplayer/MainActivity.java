package com.tvbox.autoplayer;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.media.MediaPlayer;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.widget.VideoView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {
    private static final List<String> VIDEO_EXTS = Arrays.asList(".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v", ".ts", ".3gp");
    private static final List<String> PLAYLIST_EXTS = Arrays.asList(".txt", ".m3u", ".m3u8");

    private FrameLayout rootContainer;
    private FrameLayout nativeVideoHost;
    private VideoView nativeVideoView;
    private WebView webView;
    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private long lastBackPressMs = 0L;

    private LocalHttpServer localServer;
    private int serverPort = 0;
    private ConnectivityManager.NetworkCallback networkCallback;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean nativeVideoActive = false;
    private volatile boolean nativePrepared = false;
    private volatile boolean jsFullscreenActive = false;
    private String nativeCurrentPath = "";

    private final Runnable nativeProgressTicker = new Runnable() {
        @Override
        public void run() {
            if (nativeVideoActive && nativeVideoView != null && nativePrepared && webView != null) {
                try {
                    boolean playing = nativeVideoView.isPlaying();
                    int pos = nativeVideoView.getCurrentPosition();
                    int dur = nativeVideoView.getDuration();
                    webView.evaluateJavascript(
                            "window.onNativeVideoProgress && window.onNativeVideoProgress(" + playing + "," + pos + "," + dur + ")",
                            null);
                } catch (Exception ignored) {}
                mainHandler.postDelayed(this, 1000);
            }
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideSystemUI();
        checkPermissions();

        startLocalServer();

        rootContainer = new FrameLayout(this);
        rootContainer.setBackgroundColor(Color.BLACK);

        // Native VideoView layer sits behind WebView for hardware-accelerated MP4/MKV/HEVC fallback
        nativeVideoHost = new FrameLayout(this);
        nativeVideoHost.setBackgroundColor(Color.BLACK);
        nativeVideoHost.setVisibility(View.GONE);

        nativeVideoView = new VideoView(this);
        FrameLayout.LayoutParams vvLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        vvLp.gravity = Gravity.CENTER;
        nativeVideoHost.addView(nativeVideoView, vvLp);
        rootContainer.addView(nativeVideoHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        setupNativeVideoCallbacks();

        webView = new WebView(this);
        WebView.setWebContentsDebuggingEnabled(true);
        webView.setBackgroundColor(Color.BLACK);
        webView.setFocusable(true);
        webView.setFocusableInTouchMode(true);
        rootContainer.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(rootContainer);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);

        String defaultUa = s.getUserAgentString();
        if (defaultUa != null && defaultUa.contains("; wv")) {
            s.setUserAgentString(defaultUa.replace("; wv", ""));
        }

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                if (consoleMessage != null) {
                    Log.d("AutoPlayerJS", "[" + consoleMessage.messageLevel() + "] "
                            + consoleMessage.message() + " (line " + consoleMessage.lineNumber() + ")");
                }
                return super.onConsoleMessage(consoleMessage);
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customFullscreenView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customFullscreenView = view;
                customViewCallback = callback;
                rootContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                hideSystemUI();
            }

            @Override
            public void onHideCustomView() {
                exitCustomFullscreenView();
            }
        });

        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new NativeBridge(), "AndroidBridge");

        if (serverPort > 0) {
            webView.loadUrl("http://localhost:" + serverPort + "/index.html");
        } else {
            webView.loadUrl("file:///android_asset/index.html");
        }

        registerNetworkMonitor();
    }

    private boolean hasValidatedInternet() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network active = cm.getActiveNetwork();
                if (active == null) return false;
                NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                if (caps == null) return false;
                return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            } else {
                @SuppressWarnings("deprecation")
                NetworkInfo info = cm.getActiveNetworkInfo();
                return info != null && info.isConnected();
            }
        } catch (Exception e) {
            return true;
        }
    }

    private void notifyJsNetworkState(final boolean online) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.onNetworkStatusChanged && window.onNetworkStatusChanged(" + online + ")", null);
            }
        });
    }

    private void registerNetworkMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm == null) return;
                networkCallback = new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(Network network) {
                        notifyJsNetworkState(hasValidatedInternet());
                    }

                    @Override
                    public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                        boolean ok = caps != null
                                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                        notifyJsNetworkState(ok);
                    }

                    @Override
                    public void onLost(Network network) {
                        notifyJsNetworkState(hasValidatedInternet());
                    }
                };
                cm.registerDefaultNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
        }
    }

    private void unregisterNetworkMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) cm.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
            networkCallback = null;
        }
    }

    private void setupNativeVideoCallbacks() {
        nativeVideoView.setOnPreparedListener(mp -> {
            nativePrepared = true;
            mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT);
            nativeVideoView.start();
            mainHandler.removeCallbacks(nativeProgressTicker);
            mainHandler.post(nativeProgressTicker);
            if (webView != null) {
                int dur = mp.getDuration();
                webView.evaluateJavascript(
                        "window.onNativeVideoReady && window.onNativeVideoReady(" + dur + ")", null);
            }
        });

        nativeVideoView.setOnCompletionListener(mp -> {
            nativePrepared = false;
            mainHandler.removeCallbacks(nativeProgressTicker);
            if (webView != null) {
                webView.evaluateJavascript("window.onNativeVideoEnded && window.onNativeVideoEnded()", null);
            }
        });

        nativeVideoView.setOnErrorListener((mp, what, extra) -> {
            nativePrepared = false;
            mainHandler.removeCallbacks(nativeProgressTicker);
            if (webView != null) {
                webView.evaluateJavascript(
                        "window.onNativeVideoError && window.onNativeVideoError(" + what + "," + extra + ")", null);
            }
            return true;
        });
    }

    private void startLocalServer() {
        try {
            localServer = new LocalHttpServer();
            localServer.start();
            serverPort = localServer.getPort();
        } catch (Exception e) {
            serverPort = 0;
        }
    }

    private void stopLocalServer() {
        if (localServer != null) {
            localServer.stop();
            localServer = null;
        }
    }

    private void exitCustomFullscreenView() {
        if (customFullscreenView != null) {
            rootContainer.removeView(customFullscreenView);
            customFullscreenView = null;
        }
        if (customViewCallback != null) {
            try {
                customViewCallback.onCustomViewHidden();
            } catch (Exception ignored) {}
            customViewCallback = null;
        }
        hideSystemUI();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUI();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (jsFullscreenActive && webView != null) {
            int code = event.getKeyCode();
            String action = null;
            if (code == KeyEvent.KEYCODE_DPAD_UP) action = "up";
            else if (code == KeyEvent.KEYCODE_DPAD_DOWN) action = "down";
            else if (code == KeyEvent.KEYCODE_DPAD_LEFT) action = "left";
            else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) action = "right";
            else if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                action = "center";
            }

            if (action != null) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    if ("left".equals(action) || "right".equals(action) || event.getRepeatCount() == 0) {
                        final String jsAction = action;
                        webView.evaluateJavascript(
                                "window.onTvRemoteAction && window.onTvRemoteAction('" + jsAction + "')", null);
                    }
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (customFullscreenView != null) {
            exitCustomFullscreenView();
            return;
        }
        if (webView != null) {
            webView.evaluateJavascript("window.handleAndroidBack ? window.handleAndroidBack() : false", value -> {
                if ("true".equals(value)) return;
                long now = System.currentTimeMillis();
                if (now - lastBackPressMs < 2000) {
                    finish();
                } else {
                    lastBackPressMs = now;
                    Toast.makeText(MainActivity.this, "Nhấn Back lần nữa để thoát", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUI();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        unregisterNetworkMonitor();
        mainHandler.removeCallbacks(nativeProgressTicker);
        if (nativeVideoView != null) {
            try { nativeVideoView.stopPlayback(); } catch (Exception ignored) {}
        }
        exitCustomFullscreenView();
        if (webView != null) {
            rootContainer.removeView(webView);
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        stopLocalServer();
        super.onDestroy();
    }

    private String getMimeType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
        if (lower.endsWith(".webm")) return "video/webm";
        if (lower.endsWith(".mkv")) return "video/x-matroska";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".avi")) return "video/x-msvideo";
        if (lower.endsWith(".ts")) return "video/mp2t";
        if (lower.endsWith(".3gp")) return "video/3gpp";
        return "video/mp4";
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUI() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_FULLSCREEN
        );
    }

    private void checkPermissions() {
        boolean launchedSettings = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            launchedSettings = tryStartActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            if (!launchedSettings) {
                launchedSettings = tryStartActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            }
            if (!launchedSettings) {
                requestMediaFallbackPermissions();
            }
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE}, 101);
        }

        if (!launchedSettings && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            tryStartActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        }
    }

    private void requestMediaFallbackPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.READ_MEDIA_VIDEO}, 102);
            }
        } else if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 101);
        }
    }

    private boolean tryStartActivity(Intent intent) {
        try {
            if (intent.resolveActivity(getPackageManager()) != null) {
                startActivity(intent);
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    // =========================================================================
    // Embedded HTTP/1.1 Server on localhost:<port>
    // Serves: /index.html, /localfile?path=... (RFC 7233 Range 206), /api/ytsearch?q=...
    // =========================================================================
    private class LocalHttpServer {
        private ServerSocket serverSocket;
        private ExecutorService pool;
        private volatile boolean running = false;

        void start() throws IOException {
            serverSocket = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
            running = true;
            pool = Executors.newCachedThreadPool();
            pool.execute(() -> {
                while (running) {
                    try {
                        Socket client = serverSocket.accept();
                        pool.execute(() -> handleClient(client));
                    } catch (IOException ignored) {
                        if (!running) break;
                    }
                }
            });
        }

        int getPort() {
            return serverSocket != null ? serverSocket.getLocalPort() : 0;
        }

        void stop() {
            running = false;
            try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
            if (pool != null) pool.shutdownNow();
        }

        private void handleClient(Socket socket) {
            try (Socket s = socket) {
                s.setSoTimeout(30000);
                BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                OutputStream rawOut = new BufferedOutputStream(s.getOutputStream(), 65536);

                String requestLine = reader.readLine();
                if (requestLine == null || requestLine.isEmpty()) return;

                String[] reqParts = requestLine.split(" ");
                if (reqParts.length < 2) return;
                String method = reqParts[0].toUpperCase(Locale.ROOT);
                String target = reqParts[1];

                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int idx = line.indexOf(':');
                    if (idx > 0) {
                        headers.put(line.substring(0, idx).trim().toLowerCase(Locale.ROOT),
                                line.substring(idx + 1).trim());
                    }
                }

                if ("OPTIONS".equals(method)) {
                    writeSimpleResponse(rawOut, 204, "No Content", "text/plain", new byte[0], true);
                    return;
                }

                String path = target;
                String query = "";
                int qIdx = target.indexOf('?');
                if (qIdx != -1) {
                    path = target.substring(0, qIdx);
                    query = target.substring(qIdx + 1);
                }

                if ("/".equals(path) || "/index.html".equals(path)) {
                    byte[] htmlBytes = readAssetBytes("index.html");
                    writeHtmlResponse(rawOut, htmlBytes, "HEAD".equals(method));
                } else if ("/localfile".equals(path)) {
                    String filePath = getQueryParam(query, "path");
                    serveFileOverHttp(rawOut, filePath, headers.get("range"), "HEAD".equals(method));
                } else if ("/api/ytsearch".equals(path)) {
                    String q = getQueryParam(query, "q");
                    String json = performYouTubeSearch(q);
                    writeSimpleResponse(rawOut, 200, "OK", "application/json; charset=utf-8",
                            json.getBytes(StandardCharsets.UTF_8), "HEAD".equals(method));
                } else {
                    writeSimpleResponse(rawOut, 404, "Not Found", "text/plain; charset=utf-8",
                            "Not Found".getBytes(StandardCharsets.UTF_8), "HEAD".equals(method));
                }
            } catch (Exception ignored) {
                // Client closed connection (normal during video seeking)
            }
        }

        private byte[] readAssetBytes(String assetName) throws IOException {
            try (InputStream is = getAssets().open(assetName);
                 ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
                return baos.toByteArray();
            }
        }

        private void writeHtmlResponse(OutputStream out, byte[] body, boolean headOnly) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 200 OK\r\n");
            sb.append("Content-Type: text/html; charset=utf-8\r\n");
            sb.append("Content-Length: ").append(body.length).append("\r\n");
            sb.append("Referrer-Policy: strict-origin-when-cross-origin\r\n");
            sb.append("Cache-Control: no-store\r\n");
            sb.append("Connection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
            if (!headOnly && body.length > 0) out.write(body);
            out.flush();
        }

        private void writeSimpleResponse(OutputStream out, int code, String status, String mime, byte[] body, boolean headOnly) throws IOException {
            StringBuilder sb = new StringBuilder();
            sb.append("HTTP/1.1 ").append(code).append(" ").append(status).append("\r\n");
            sb.append("Content-Type: ").append(mime).append("\r\n");
            sb.append("Content-Length: ").append(body.length).append("\r\n");
            sb.append("Access-Control-Allow-Origin: *\r\n");
            sb.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n");
            sb.append("Access-Control-Allow-Headers: Range, Content-Type\r\n");
            sb.append("Cache-Control: no-store\r\n");
            sb.append("Connection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
            if (!headOnly && body.length > 0) out.write(body);
            out.flush();
        }

        private void serveFileOverHttp(OutputStream out, String filePath, String rangeHeader, boolean headOnly) throws IOException {
            if (filePath == null || filePath.isEmpty()) {
                writeSimpleResponse(out, 400, "Bad Request", "text/plain", "Missing path".getBytes(StandardCharsets.UTF_8), headOnly);
                return;
            }
            File file = new File(filePath);
            if (!file.exists() || !file.isFile()) {
                writeSimpleResponse(out, 404, "Not Found", "text/plain", "File not found".getBytes(StandardCharsets.UTF_8), headOnly);
                return;
            }
            if (!file.canRead()) {
                writeSimpleResponse(out, 403, "Forbidden", "text/plain", "Permission denied".getBytes(StandardCharsets.UTF_8), headOnly);
                return;
            }

            long fileLen = file.length();
            if (fileLen <= 0) {
                writeSimpleResponse(out, 404, "Not Found", "text/plain", "Empty file".getBytes(StandardCharsets.UTF_8), headOnly);
                return;
            }

            String mime = getMimeType(file.getName());
            long start = 0;
            long end = fileLen - 1;
            boolean isPartial = false;

            if (rangeHeader != null && rangeHeader.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
                try {
                    String spec = rangeHeader.substring(6).trim();
                    int comma = spec.indexOf(',');
                    if (comma != -1) spec = spec.substring(0, comma).trim();
                    int dash = spec.indexOf('-');
                    if (dash != -1) {
                        String s1 = spec.substring(0, dash).trim();
                        String s2 = spec.substring(dash + 1).trim();
                        if (s1.isEmpty()) {
                            long suffix = Long.parseLong(s2);
                            start = Math.max(0L, fileLen - suffix);
                            end = fileLen - 1;
                        } else {
                            start = Long.parseLong(s1);
                            end = s2.isEmpty() ? (fileLen - 1) : Long.parseLong(s2);
                        }
                        if (start < 0 || start >= fileLen) {
                            String resp416 = "HTTP/1.1 416 Range Not Satisfiable\r\n"
                                    + "Content-Range: bytes */" + fileLen + "\r\n"
                                    + "Content-Length: 0\r\n"
                                    + "Connection: close\r\n\r\n";
                            out.write(resp416.getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                            return;
                        }
                        if (end >= fileLen) end = fileLen - 1;
                        if (end >= start) isPartial = true;
                    }
                } catch (Exception ignored) {
                    isPartial = false;
                    start = 0;
                    end = fileLen - 1;
                }
            }

            long contentLen = end - start + 1;
            StringBuilder sb = new StringBuilder();
            if (isPartial) {
                sb.append("HTTP/1.1 206 Partial Content\r\n");
                sb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(fileLen).append("\r\n");
            } else {
                sb.append("HTTP/1.1 200 OK\r\n");
            }
            sb.append("Content-Type: ").append(mime).append("\r\n");
            sb.append("Content-Length: ").append(contentLen).append("\r\n");
            sb.append("Accept-Ranges: bytes\r\n");
            sb.append("Access-Control-Allow-Origin: *\r\n");
            sb.append("Connection: close\r\n\r\n");
            out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));

            if (!headOnly) {
                try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                    raf.seek(start);
                    byte[] buf = new byte[65536];
                    long remaining = contentLen;
                    while (remaining > 0) {
                        int toRead = (int) Math.min(buf.length, remaining);
                        int n = raf.read(buf, 0, toRead);
                        if (n == -1) break;
                        out.write(buf, 0, n);
                        remaining -= n;
                    }
                }
            }
            out.flush();
        }

        private String getQueryParam(String query, String key) {
            if (query == null || query.isEmpty()) return "";
            for (String pair : query.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0 && key.equals(pair.substring(0, eq))) {
                    try {
                        return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                    } catch (Exception e) {
                        return pair.substring(eq + 1);
                    }
                }
            }
            return "";
        }
    }

    // =========================================================================
    // Live YouTube Clip Search (parses ytInitialData JSON, no API key required)
    // =========================================================================
    private String performYouTubeSearch(String query) {
        JSONArray results = new JSONArray();
        if (query == null || query.trim().isEmpty()) return results.toString();
        try {
            String searchUrl = "https://www.youtube.com/results?search_query="
                    + URLEncoder.encode(query.trim(), "UTF-8") + "&hl=vi&gl=VN";
            HttpURLConnection conn = (HttpURLConnection) new URL(searchUrl).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(15000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36");
            conn.setRequestProperty("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8");
            conn.setRequestProperty("Cookie", "SOCS=CAI; CONSENT=YES+cb.20210328-17-p0.en+FX+667");

            StringBuilder html = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(new BufferedInputStream(conn.getInputStream()), StandardCharsets.UTF_8))) {
                char[] buf = new char[16384];
                int n;
                while ((n = br.read(buf)) != -1) html.append(buf, 0, n);
            }
            conn.disconnect();

            String jsonStr = extractYtInitialDataJson(html.toString());
            if (jsonStr != null) {
                JSONObject root = new JSONObject(jsonStr);
                Set<String> seenIds = new HashSet<>();
                collectVideoRenderers(root, results, seenIds, 18);
            }
        } catch (Exception ignored) {}
        return results.toString();
    }

    private String extractYtInitialDataJson(String html) {
        String[] markers = {"var ytInitialData = ", "window[\"ytInitialData\"] = ", "ytInitialData = "};
        int start = -1;
        for (String m : markers) {
            int idx = html.indexOf(m);
            if (idx != -1) {
                start = html.indexOf('{', idx + m.length());
                if (start != -1) break;
            }
        }
        if (start == -1) return null;

        int depth = 0;
        boolean inStr = false;
        boolean escaped = false;
        for (int i = start; i < html.length(); i++) {
            char c = html.charAt(i);
            if (inStr) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inStr = false;
                }
            } else {
                if (c == '"') {
                    inStr = true;
                } else if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return html.substring(start, i + 1);
                    }
                }
            }
        }
        return null;
    }

    private void collectVideoRenderers(Object node, JSONArray out, Set<String> seenIds, int limit) {
        if (out.length() >= limit || node == null) return;
        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            if (obj.has("videoRenderer")) {
                JSONObject vr = obj.optJSONObject("videoRenderer");
                if (vr != null) {
                    String vid = vr.optString("videoId", "");
                    if (vid.length() == 11 && !seenIds.contains(vid)) {
                        String title = extractYtText(vr.optJSONObject("title"));
                        if (!title.isEmpty()) {
                            seenIds.add(vid);
                            String dur = extractYtText(vr.optJSONObject("lengthText"));
                            String channel = extractYtText(vr.optJSONObject("ownerText"));
                            if (channel.isEmpty()) channel = extractYtText(vr.optJSONObject("longBylineText"));
                            try {
                                JSONObject item = new JSONObject();
                                item.put("videoId", vid);
                                item.put("title", title);
                                item.put("duration", dur.isEmpty() ? "LIVE" : dur);
                                item.put("channel", channel);
                                item.put("thumbnail", "https://i.ytimg.com/vi/" + vid + "/mqdefault.jpg");
                                item.put("url", "https://www.youtube.com/watch?v=" + vid);
                                out.put(item);
                            } catch (Exception ignored) {}
                        }
                    }
                }
            }
            JSONArray names = obj.names();
            if (names != null) {
                for (int i = 0; i < names.length() && out.length() < limit; i++) {
                    String k = names.optString(i);
                    collectVideoRenderers(obj.opt(k), out, seenIds, limit);
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length() && out.length() < limit; i++) {
                collectVideoRenderers(arr.opt(i), out, seenIds, limit);
            }
        }
    }

    private String extractYtText(JSONObject obj) {
        if (obj == null) return "";
        String simple = obj.optString("simpleText", "");
        if (!simple.isEmpty()) return simple;
        JSONArray runs = obj.optJSONArray("runs");
        if (runs != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < runs.length(); i++) {
                JSONObject r = runs.optJSONObject(i);
                if (r != null) sb.append(r.optString("text", ""));
            }
            return sb.toString().trim();
        }
        return "";
    }

    // =========================================================================
    // Javascript Bridge exposed to index.html as window.AndroidBridge
    // =========================================================================
    public class NativeBridge {
        private File getPrimaryPlaylistFile() {
            File dir = new File(Environment.getExternalStorageDirectory(), "AutoPlayerTV");
            if (!dir.exists()) dir.mkdirs();
            return new File(dir, "playlist.txt");
        }

        private File getFallbackPlaylistFile() {
            File base = getExternalFilesDir(null);
            if (base == null) base = getFilesDir();
            if (!base.exists()) base.mkdirs();
            return new File(base, "playlist.txt");
        }

        private File resolveWritablePlaylistFile() {
            File primary = getPrimaryPlaylistFile();
            File parent = primary.getParentFile();
            if (parent != null && (parent.exists() || parent.mkdirs()) && parent.canWrite()) {
                return primary;
            }
            return getFallbackPlaylistFile();
        }

        @JavascriptInterface
        public int getLocalServerPort() {
            return serverPort;
        }

        @JavascriptInterface
        public boolean isNetworkAvailable() {
            return hasValidatedInternet();
        }

        @JavascriptInterface
        public void setFullscreenState(boolean isFs) {
            jsFullscreenActive = isFs;
        }

        @JavascriptInterface
        public String checkFileStatus(String filePath) {
            try {
                if (filePath == null || filePath.isEmpty()) return "missing";
                File f = new File(filePath);
                if (!f.exists()) return "not_found";
                if (!f.canRead()) return "no_permission";
                if (f.length() <= 0) return "empty";
                return "ok";
            } catch (Exception e) {
                return "error:" + e.getMessage();
            }
        }

        @JavascriptInterface
        public void requestStoragePermissionNow() {
            mainHandler.post(MainActivity.this::checkPermissions);
        }

        // --- Native Hardware VideoView Fallback Controls ---
        @JavascriptInterface
        public void nativePlayVideo(String filePath, float leftCss, float topCss, float widthCss, float heightCss) {
            mainHandler.post(() -> {
                try {
                    File f = new File(filePath);
                    if (!f.exists() || !f.canRead()) {
                        if (webView != null) {
                            webView.evaluateJavascript("window.onNativeVideoError && window.onNativeVideoError(-1,-1)", null);
                        }
                        return;
                    }
                    nativeCurrentPath = filePath;
                    nativeVideoActive = true;
                    nativePrepared = false;
                    applyNativeBounds(leftCss, topCss, widthCss, heightCss);
                    nativeVideoHost.setVisibility(View.VISIBLE);
                    if (webView != null) webView.setBackgroundColor(Color.TRANSPARENT);
                    nativeVideoView.stopPlayback();
                    nativeVideoView.setVideoPath(f.getAbsolutePath());
                } catch (Exception e) {
                    if (webView != null) {
                        webView.evaluateJavascript("window.onNativeVideoError && window.onNativeVideoError(-2,-2)", null);
                    }
                }
            });
        }

        @JavascriptInterface
        public void nativeUpdateBounds(float leftCss, float topCss, float widthCss, float heightCss) {
            mainHandler.post(() -> {
                if (nativeVideoActive) {
                    applyNativeBounds(leftCss, topCss, widthCss, heightCss);
                }
            });
        }

        private void applyNativeBounds(float leftCss, float topCss, float widthCss, float heightCss) {
            float density = getResources().getDisplayMetrics().density;
            int l = Math.max(0, Math.round(leftCss * density));
            int t = Math.max(0, Math.round(topCss * density));
            int w = Math.max(1, Math.round(widthCss * density));
            int h = Math.max(1, Math.round(heightCss * density));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, h);
            lp.leftMargin = l;
            lp.topMargin = t;
            nativeVideoHost.setLayoutParams(lp);
        }

        @JavascriptInterface
        public boolean nativeTogglePlayPause() {
            final boolean[] nowPlaying = {false};
            mainHandler.post(() -> {
                if (!nativeVideoActive || nativeVideoView == null || !nativePrepared) return;
                try {
                    if (nativeVideoView.isPlaying()) {
                        nativeVideoView.pause();
                        if (webView != null) {
                            webView.evaluateJavascript("window.onNativePlayStateChanged && window.onNativePlayStateChanged(false)", null);
                        }
                    } else {
                        nativeVideoView.start();
                        if (webView != null) {
                            webView.evaluateJavascript("window.onNativePlayStateChanged && window.onNativePlayStateChanged(true)", null);
                        }
                    }
                } catch (Exception ignored) {}
            });
            return nowPlaying[0];
        }

        @JavascriptInterface
        public void nativeSeekBy(int deltaSeconds) {
            mainHandler.post(() -> {
                if (!nativeVideoActive || nativeVideoView == null || !nativePrepared) return;
                try {
                    int dur = nativeVideoView.getDuration();
                    int pos = nativeVideoView.getCurrentPosition();
                    int target = pos + (deltaSeconds * 1000);
                    if (target < 0) target = 0;
                    if (dur > 0 && target > dur - 1000) target = Math.max(0, dur - 1000);
                    nativeVideoView.seekTo(target);
                    final int finalTarget = target;
                    final int finalDur = dur;
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "window.onNativeSeeked && window.onNativeSeeked(" + finalTarget + "," + finalDur + "," + deltaSeconds + ")",
                                null);
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void nativeStopVideo() {
            mainHandler.post(() -> {
                nativeVideoActive = false;
                nativePrepared = false;
                nativeCurrentPath = "";
                mainHandler.removeCallbacks(nativeProgressTicker);
                try { if (nativeVideoView != null) nativeVideoView.stopPlayback(); } catch (Exception ignored) {}
                if (nativeVideoHost != null) nativeVideoHost.setVisibility(View.GONE);
                if (webView != null) webView.setBackgroundColor(Color.BLACK);
            });
        }

        // --- Storage & Folder Browsing ---
        @JavascriptInterface
        public String listStorages() {
            Map<String, String> found = getStorageMap();
            JSONArray arr = new JSONArray();
            for (Map.Entry<String, String> entry : found.entrySet()) {
                try {
                    arr.put(new JSONObject().put("name", entry.getValue()).put("path", entry.getKey()));
                } catch (Exception ignored) {}
            }
            return arr.toString();
        }

        private Map<String, String> getStorageMap() {
            Map<String, String> found = new LinkedHashMap<>();
            try {
                File internal = Environment.getExternalStorageDirectory();
                if (internal != null && internal.exists() && internal.canRead()) {
                    found.put(internal.getAbsolutePath(), "Bộ nhớ trong (/sdcard)");
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    StorageManager sm = (StorageManager) getSystemService(Context.STORAGE_SERVICE);
                    if (sm != null) {
                        for (StorageVolume vol : sm.getStorageVolumes()) {
                            File dir = vol.getDirectory();
                            if (dir != null && dir.exists() && dir.canRead()) {
                                String path = dir.getAbsolutePath();
                                if (!found.containsKey(path)) {
                                    String label = vol.getDescription(MainActivity.this);
                                    found.put(path, (vol.isRemovable() ? "USB: " : "Ổ đĩa: ") + (label != null ? label : dir.getName()));
                                }
                            }
                        }
                    }
                }
                File[] mounts = new File("/storage").listFiles();
                if (mounts != null) {
                    for (File m : mounts) {
                        String n = m.getName();
                        if (!n.equals("emulated") && !n.equals("self") && m.isDirectory() && m.canRead()) {
                            String path = m.getAbsolutePath();
                            if (!found.containsKey(path)) {
                                found.put(path, "USB (" + n + ")");
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}
            return found;
        }

        @JavascriptInterface
        public String listSubFolders(String dirPath) {
            JSONArray arr = new JSONArray();
            try {
                File[] files = new File(dirPath).listFiles();
                if (files != null) {
                    Arrays.sort(files);
                    for (File f : files) {
                        if (f.isDirectory() && !f.getName().startsWith(".") && f.canRead()) {
                            arr.put(new JSONObject().put("name", f.getName()).put("path", f.getAbsolutePath()));
                        }
                    }
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        // List both subfolders and existing playlist files (.txt, .m3u, .m3u8) for Playlist File Picker
        @JavascriptInterface
        public String listFoldersAndPlaylists(String dirPath) {
            JSONArray arr = new JSONArray();
            try {
                File[] files = new File(dirPath).listFiles();
                if (files != null) {
                    Arrays.sort(files);
                    for (File f : files) {
                        if (f.isDirectory() && !f.getName().startsWith(".") && f.canRead()) {
                            arr.put(new JSONObject()
                                    .put("type", "dir")
                                    .put("name", f.getName())
                                    .put("path", f.getAbsolutePath()));
                        }
                    }
                    for (File f : files) {
                        if (f.isFile() && f.canRead() && isPlaylistFile(f.getName())) {
                            arr.put(new JSONObject()
                                    .put("type", "file")
                                    .put("name", f.getName())
                                    .put("path", f.getAbsolutePath()));
                        }
                    }
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        // Quick discovery of existing playlist files in AutoPlayerTV folder, Download, and USB roots
        @JavascriptInterface
        public String findQuickPlaylists() {
            JSONArray arr = new JSONArray();
            Set<String> added = new HashSet<>();
            List<File> searchDirs = new ArrayList<>();
            searchDirs.add(new File(Environment.getExternalStorageDirectory(), "AutoPlayerTV"));
            searchDirs.add(new File(Environment.getExternalStorageDirectory(), "Download"));
            searchDirs.add(getFallbackPlaylistFile().getParentFile());
            for (String storagePath : getStorageMap().keySet()) {
                searchDirs.add(new File(storagePath));
            }
            for (File dir : searchDirs) {
                if (dir == null || !dir.exists() || !dir.isDirectory() || !dir.canRead()) continue;
                File[] files = dir.listFiles();
                if (files == null) continue;
                Arrays.sort(files);
                for (File f : files) {
                    if (f.isFile() && f.canRead() && isPlaylistFile(f.getName())) {
                        String abs = f.getAbsolutePath();
                        if (!added.contains(abs)) {
                            added.add(abs);
                            try {
                                arr.put(new JSONObject()
                                        .put("name", f.getName())
                                        .put("path", abs));
                            } catch (Exception ignored) {}
                        }
                    }
                }
            }
            return arr.toString();
        }

        private boolean isPlaylistFile(String name) {
            String lower = name.toLowerCase(Locale.ROOT);
            for (String ext : PLAYLIST_EXTS) {
                if (lower.endsWith(ext)) return true;
            }
            return false;
        }

        @JavascriptInterface
        public String loadPlaylistFromFile(String filePath) {
            if (filePath == null || filePath.isEmpty()) return "";
            File f = new File(filePath);
            if (!f.exists() || !f.canRead()) return "";
            File baseDir = f.getParentFile();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                    // Resolve relative local file paths against the playlist file's folder
                    if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")
                            && !trimmed.startsWith("file://") && !trimmed.startsWith("/")) {
                        if (baseDir != null) {
                            File resolved = new File(baseDir, trimmed);
                            sb.append("file://").append(resolved.getAbsolutePath()).append("\n");
                            continue;
                        }
                    }
                    sb.append(trimmed).append("\n");
                }
            } catch (Exception ignored) {}
            String content = sb.toString();
            if (!content.isEmpty()) {
                savePlaylistTxt(content);
            }
            return content;
        }

        @JavascriptInterface
        public String scanFolderAndSavePlaylist(String folderPath) {
            Set<String> lines = new LinkedHashSet<>();
            String current = loadPlaylistTxt();
            for (String line : current.split("\r?\n")) {
                line = line.trim();
                if (line.startsWith("http://") || line.startsWith("https://")) {
                    lines.add(line);
                }
            }

            File folder = new File(folderPath);
            scanRecursive(folder, lines);

            StringBuilder sb = new StringBuilder();
            for (String l : lines) sb.append(l).append("\n");
            String finalContent = sb.toString();

            savePlaylistTxt(finalContent);
            if (folder.canWrite()) {
                writeFile(new File(folder, "playlist.txt"), finalContent);
            }
            return finalContent;
        }

        private void scanRecursive(File dir, Set<String> lines) {
            File[] files = dir.listFiles();
            if (files == null) return;
            Arrays.sort(files);
            for (File f : files) {
                if (f.isDirectory() && !f.getName().startsWith(".")) {
                    scanRecursive(f, lines);
                } else if (f.isFile()) {
                    String lower = f.getName().toLowerCase(Locale.ROOT);
                    for (String ext : VIDEO_EXTS) {
                        if (lower.endsWith(ext)) {
                            lines.add("file://" + f.getAbsolutePath());
                            break;
                        }
                    }
                }
            }
        }

        @JavascriptInterface
        public String savePlaylistTxt(String content) {
            File target = resolveWritablePlaylistFile();
            if (writeFile(target, content)) {
                return target.getAbsolutePath();
            }
            File fallback = getFallbackPlaylistFile();
            writeFile(fallback, content);
            return fallback.getAbsolutePath();
        }

        @JavascriptInterface
        public String loadPlaylistTxt() {
            File f = getPrimaryPlaylistFile();
            if (!f.exists() || !f.canRead()) {
                f = getFallbackPlaylistFile();
            }
            if (!f.exists() || !f.canRead()) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append("\n");
            } catch (Exception ignored) {}
            return sb.toString();
        }

        private boolean writeFile(File file, String content) {
            try (FileOutputStream fos = new FileOutputStream(file, false)) {
                fos.write(content.getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }
}
