package com.arcanocraft.android;

import android.app.Activity;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.util.Enumeration;

public final class MainActivity extends Activity {
    private static final String ASSET_HOST = "appassets.androidplatform.net";
    private WebView gameView;
    private LanGameServer lanServer;
    private boolean lanServerReady;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        enterImmersiveMode();

        try {
            lanServer = new LanGameServer(getAssets());
            lanServer.start();
            lanServerReady = true;
        } catch (Exception error) {
            lanServerReady = false;
            android.util.Log.e("ArcanoLAN", "Could not start the local game server", error);
        }

        gameView = new WebView(this);
        gameView.setBackgroundColor(Color.rgb(7, 29, 25));
        gameView.setLayerType(View.LAYER_TYPE_HARDWARE, null);

        WebSettings settings = gameView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        gameView.addJavascriptInterface(new HostBridge(), "AndroidHost");

        WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        gameView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
                return assetLoader.shouldInterceptRequest(Uri.parse(url));
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String host = request.getUrl().getHost();
                return !isAllowedLocalHost(host);
            }
        });
        gameView.setWebChromeClient(new WebChromeClient());
        setContentView(gameView);
        gameView.loadUrl("https://" + ASSET_HOST + "/assets/game.html?nativeBootstrap=1");
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (gameView != null) {
            gameView.onResume();
            gameView.resumeTimers();
        }
        enterImmersiveMode();
    }

    @Override
    protected void onPause() {
        if (gameView != null) {
            gameView.onPause();
            gameView.pauseTimers();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (gameView != null) {
            gameView.stopLoading();
            gameView.removeJavascriptInterface("AndroidHost");
            gameView.setWebChromeClient(null);
            gameView.setWebViewClient(null);
            gameView.destroy();
            gameView = null;
        }
        if (lanServer != null) {
            lanServer.close();
            lanServer = null;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            enterImmersiveMode();
        }
    }

    private boolean isAllowedLocalHost(String host) {
        if (host == null) return false;
        if ("127.0.0.1".equals(host) || "localhost".equals(host) || ASSET_HOST.equals(host)) return true;
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        try {
            int first = Integer.parseInt(parts[0]);
            int second = Integer.parseInt(parts[1]);
            return first == 10 || first == 192 && second == 168 || first == 172 && second >= 16 && second <= 31;
        } catch (NumberFormatException error) {
            return false;
        }
    }

    private String getLocalGameAddress() {
        return lanServerReady ? "http://127.0.0.1:" + LanGameServer.PORT + "/" : "";
    }

    private String getJoinAddress() {
        if (!lanServerReady) return "";
        String ip = getLanIpAddress();
        return ip.isEmpty() ? "" : "http://" + ip + ":" + LanGameServer.PORT + "/";
    }

    private boolean shouldMigrateLegacyStorage() {
        return !getSharedPreferences("arcano3d_storage_migration", MODE_PRIVATE).getBoolean("complete", false);
    }

    private void saveLegacyStorage(String data) {
        getSharedPreferences("arcano3d_storage_migration", MODE_PRIVATE).edit()
                .putString("legacy_data", data)
                .putBoolean("complete", true)
                .apply();
    }

    private String consumeLegacyStorage() {
        android.content.SharedPreferences preferences = getSharedPreferences("arcano3d_storage_migration", MODE_PRIVATE);
        String data = preferences.getString("legacy_data", "");
        if (!data.isEmpty()) preferences.edit().remove("legacy_data").apply();
        return data;
    }

    private String getLanIpAddress() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            String fallback = "";
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback()) continue;
                Enumeration<java.net.InetAddress> addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    java.net.InetAddress address = addresses.nextElement();
                    if (!(address instanceof Inet4Address) || !address.isSiteLocalAddress()) continue;
                    String ip = address.getHostAddress();
                    if (network.getName().startsWith("wlan") || network.getName().startsWith("ap")) return ip;
                    if (fallback.isEmpty()) fallback = ip;
                }
            }
            return fallback;
        } catch (Exception error) {
            android.util.Log.w("ArcanoLAN", "Could not determine the Wi-Fi address", error);
            return "";
        }
    }

    private final class HostBridge {
        @JavascriptInterface
        public String getJoinAddress() {
            return MainActivity.this.getJoinAddress();
        }

        @JavascriptInterface
        public String getLocalGameAddress() {
            return MainActivity.this.getLocalGameAddress();
        }

        @JavascriptInterface
        public boolean shouldMigrateLegacyStorage() {
            return MainActivity.this.shouldMigrateLegacyStorage();
        }

        @JavascriptInterface
        public void saveLegacyStorage(String data) {
            MainActivity.this.saveLegacyStorage(data);
        }

        @JavascriptInterface
        public String consumeLegacyStorage() {
            return MainActivity.this.consumeLegacyStorage();
        }
    }

    private void enterImmersiveMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) {
                controller.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
                controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            );
        }
    }
}
