package com.example.rosradio;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQUEST_CODE = 1001;
    private static final int RUNTIME_PERMISSIONS_REQUEST_CODE = 1002;
    private static final int AUDIO_PERMISSION_REQUEST_CODE = 1003;
    private static final int NOTIFICATIONS_PERMISSION_REQUEST_CODE = 1004;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private GeolocationPermissions.Callback pendingGeoCallback;
    private String pendingGeoOrigin;
    private PermissionRequest pendingMediaRequest;

    private boolean isRadioPlaying = false;
    private String currentRadioTitle = "Радио";
    private boolean notificationPromptShown = false;
    private boolean notificationSettingsOpened = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (getActionBar() != null) {
            getActionBar().hide();
        }

        Window window = getWindow();
        window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);

        View decor = window.getDecorView();
        int layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        decor.setSystemUiVisibility(layoutFlags);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.parseColor("#0b1120"));

        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webview);
        webView.setBackgroundColor(Color.parseColor("#0b1120"));

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request == null || request.getUrl() == null) {
                    return false;
                }
                return handleExternalUrl(request.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleExternalUrl(url);
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(
                    String url,
                    String userAgent,
                    String contentDisposition,
                    String mimetype,
                    long contentLength
            ) {
                String filename = "radio-stations.json";
                if (contentDisposition != null && contentDisposition.contains("filename=")) {
                    int idx = contentDisposition.indexOf("filename=");
                    String raw = contentDisposition.substring(idx + 9).replace("\"", "").trim();
                    if (!raw.isEmpty()) {
                        filename = raw.replaceAll("[^a-zA-Z0-9._-]", "_");
                    }
                }

                if (url != null && url.startsWith("blob:")) {
                    String safeUrl = url.replace("\\", "\\\\").replace("'", "\\'");
                    String safeFile = filename.replace("\\", "\\\\").replace("'", "\\'");
                    String js = "(function(){"
                            + "fetch('" + safeUrl + "')"
                            + ".then(function(r){return r.text();})"
                            + ".then(function(txt){"
                            + "  if(window.AndroidTheme && window.AndroidTheme.saveJson){"
                            + "    window.AndroidTheme.saveJson('" + safeFile + "', txt);"
                            + "  }"
                            + "});"
                            + "})();";
                    webView.evaluateJavascript(js, null);
                    return;
                }

                if (url != null && url.startsWith("data:")) {
                    int comma = url.indexOf(',');
                    if (comma != -1) {
                        String meta = url.substring(5, comma);
                        String body = url.substring(comma + 1);
                        String text;
                        if (meta.contains(";base64")) {
                            byte[] decoded = Base64.decode(body, Base64.DEFAULT);
                            text = new String(decoded, StandardCharsets.UTF_8);
                        } else {
                            text = Uri.decode(body);
                        }
                        writeJsonToDisk(filename, text);
                        return;
                    }
                }

                if (url != null) {
                    handleExternalUrl(url);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    boolean hasFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
                    boolean hasCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
                    if (!hasFine && !hasCoarse) {
                        pendingGeoCallback = callback;
                        pendingGeoOrigin = origin;
                        requestPermissions(
                                new String[]{
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                },
                                RUNTIME_PERMISSIONS_REQUEST_CODE
                        );
                        return;
                    }
                }
                callback.invoke(origin, true, false);
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP || request == null) {
                    return;
                }
                String[] requested = request.getResources();
                List<String> neededRuntimePermissions = new ArrayList<>();

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && requested != null) {
                    for (String res : requested) {
                        if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                neededRuntimePermissions.add(Manifest.permission.RECORD_AUDIO);
                            }
                        }
                    }
                }

                if (!neededRuntimePermissions.isEmpty()) {
                    if (pendingMediaRequest != null) {
                        pendingMediaRequest.deny();
                    }
                    pendingMediaRequest = request;
                    requestPermissions(
                            neededRuntimePermissions.toArray(new String[0]),
                            AUDIO_PERMISSION_REQUEST_CODE
                    );
                    return;
                }

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        request.grant(request.getResources());
                    }
                });
            }

            @Override
            public boolean onShowFileChooser(
                    WebView view,
                    ValueCallback<Uri[]> callback,
                    FileChooserParams fileChooserParams
            ) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                    filePathCallback = null;
                }
                filePathCallback = callback;

                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                String[] extraMimeTypes = new String[]{
                        "application/json",
                        "text/json",
                        "text/plain",
                        "application/octet-stream"
                };
                intent.putExtra(Intent.EXTRA_MIME_TYPES, extraMimeTypes);

                Intent chooser = Intent.createChooser(intent, "Выберите JSON-файл");
                try {
                    startActivityForResult(chooser, FILE_CHOOSER_REQUEST_CODE);
                } catch (ActivityNotFoundException e) {
                    if (filePathCallback != null) {
                        filePathCallback.onReceiveValue(null);
                        filePathCallback = null;
                    }
                    return false;
                }
                return true;
            }
        });

        webView.addJavascriptInterface(new ThemeBridge(), "AndroidTheme");
        webView.loadUrl("file:///android_asset/index.html");
        handleStopIntent(getIntent());
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            return;
        }
        if (!notificationPromptShown) {
            notificationPromptShown = true;
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATIONS_PERMISSION_REQUEST_CODE
            );
        }
    }

    private void openNotificationSettingsFallback() {
        if (notificationSettingsOpened) {
            return;
        }
        notificationSettingsOpened = true;
        try {
            Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            intent.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(intent);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleStopIntent(intent);
    }

    private void handleStopIntent(Intent intent) {
        if (intent != null && RadioPlaybackService.ACTION_STOP_FROM_NOTIFICATION.equals(intent.getAction())) {
            syncPlaybackService(false, "");
            if (webView != null) {
                webView.evaluateJavascript(
                        "if (typeof stopPlayback === 'function') { stopPlayback(); }",
                        null
                );
            }
        }
    }

    private void syncPlaybackService(final boolean playing, final String title) {
        isRadioPlaying = playing;
        if (title != null && !title.trim().isEmpty()) {
            currentRadioTitle = title.trim();
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    Intent serviceIntent = new Intent(MainActivity.this, RadioPlaybackService.class);
                    if (playing) {
                        serviceIntent.setAction(RadioPlaybackService.ACTION_START);
                        serviceIntent.putExtra(RadioPlaybackService.EXTRA_TITLE, currentRadioTitle);
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(serviceIntent);
                        } else {
                            startService(serviceIntent);
                        }
                    } else {
                        serviceIntent.setAction(RadioPlaybackService.ACTION_STOP);
                        startService(serviceIntent);
                    }
                } catch (Exception ignored) {
                }
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            webView.resumeTimers();
            webView.post(new Runnable() {
                @Override
                public void run() {
                    requestNotificationPermissionIfNeeded();
                }
            });
        } else {
            requestNotificationPermissionIfNeeded();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null && !isRadioPlaying) {
            webView.pauseTimers();
        }
    }

    private void writeJsonToDisk(String filename, String jsonText) {
        final String safeName = (filename == null || filename.trim().isEmpty())
                ? "radio-stations.json"
                : filename.replaceAll("[^a-zA-Z0-9._-]", "_");
        final byte[] bytes = jsonText.getBytes(StandardCharsets.UTF_8);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver resolver = getContentResolver();
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    throw new IllegalStateException("Не удалось создать файл в Загрузках");
                }
                try (OutputStream os = resolver.openOutputStream(uri)) {
                    if (os == null) {
                        throw new IllegalStateException("Не удалось открыть поток записи");
                    }
                    os.write(bytes);
                    os.flush();
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(
                                MainActivity.this,
                                "Сохранено в Загрузки: " + safeName,
                                Toast.LENGTH_LONG
                        ).show();
                    }
                });
                return;
            }

            File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!downloadsDir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                downloadsDir.mkdirs();
            }
            final File outFile = new File(downloadsDir, safeName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(bytes);
                fos.flush();
            }
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(
                            MainActivity.this,
                            "Сохранено: " + outFile.getAbsolutePath(),
                            Toast.LENGTH_LONG
                    ).show();
                }
            });
        } catch (final Exception e) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(
                            MainActivity.this,
                            "Ошибка экспорта: " + e.getMessage(),
                            Toast.LENGTH_LONG
                    ).show();
                }
            });
        }
    }

    private boolean handleExternalUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        String lower = url.toLowerCase();
        if (lower.startsWith("file:///android_asset/")
                || lower.startsWith("about:blank")
                || lower.startsWith("data:")
                || lower.startsWith("blob:")) {
            return false;
        }
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return true;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        } catch (ActivityNotFoundException ignored) {
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != FILE_CHOOSER_REQUEST_CODE) {
            return;
        }
        if (filePathCallback == null) {
            return;
        }

        Uri[] results = null;
        if (resultCode == Activity.RESULT_OK && data != null) {
            String dataString = data.getDataString();
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                results = new Uri[count];
                for (int i = 0; i < count; i++) {
                    results[i] = data.getClipData().getItemAt(i).getUri();
                }
            } else if (dataString != null) {
                results = new Uri[]{Uri.parse(dataString)};
            }
        }

        filePathCallback.onReceiveValue(results);
        filePathCallback = null;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == RUNTIME_PERMISSIONS_REQUEST_CODE && pendingGeoCallback != null) {
            boolean granted = false;
            if (grantResults != null) {
                for (int res : grantResults) {
                    if (res == PackageManager.PERMISSION_GRANTED) {
                        granted = true;
                        break;
                    }
                }
            }
            pendingGeoCallback.invoke(pendingGeoOrigin, granted, false);
            pendingGeoCallback = null;
            pendingGeoOrigin = null;
        } else if (requestCode == AUDIO_PERMISSION_REQUEST_CODE && pendingMediaRequest != null) {
            final PermissionRequest req = pendingMediaRequest;
            pendingMediaRequest = null;
            boolean audioGranted = false;
            if (grantResults != null) {
                for (int res : grantResults) {
                    if (res == PackageManager.PERMISSION_GRANTED) {
                        audioGranted = true;
                        break;
                    }
                }
            }
            final boolean grantedFinal = audioGranted;
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (grantedFinal) {
                        req.grant(req.getResources());
                    } else {
                        req.deny();
                    }
                }
            });
        } else if (requestCode == NOTIFICATIONS_PERMISSION_REQUEST_CODE) {
            boolean granted = grantResults != null
                    && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                    openNotificationSettingsFallback();
                }
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView != null && webView.canGoBack()) {
            webView.goBack();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void applyTopBarTheme(final String hexColor, final boolean lightIcons) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                int parsed = Color.parseColor("#0b1120");
                try {
                    parsed = Color.parseColor(hexColor);
                } catch (Exception ignored) {
                }

                Window window = getWindow();
                window.setStatusBarColor(parsed);
                window.setNavigationBarColor(parsed);
                if (webView != null) {
                    webView.setBackgroundColor(parsed);
                }

                View decor = window.getDecorView();
                int vis = decor.getSystemUiVisibility();
                int layoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    if (lightIcons) {
                        vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    } else {
                        vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    }
                }
                decor.setSystemUiVisibility(vis | layoutFlags);
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        if (pendingMediaRequest != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            pendingMediaRequest.deny();
            pendingMediaRequest = null;
        }
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    public class ThemeBridge {
        @JavascriptInterface
        public void setTopBarColor(String hexColor, boolean lightIcons) {
            applyTopBarTheme(hexColor, lightIcons);
        }

        @JavascriptInterface
        public void setPlaybackState(boolean playing, String title) {
            syncPlaybackService(playing, title);
        }

        @JavascriptInterface
        public void saveJson(String filename, String jsonText) {
            writeJsonToDisk(filename, jsonText);
        }

        @JavascriptInterface
        public void requestMicrophonePermission() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            requestPermissions(
                                    new String[]{Manifest.permission.RECORD_AUDIO},
                                    AUDIO_PERMISSION_REQUEST_CODE
                            );
                        }
                    });
                }
            }
        }
    }
}
