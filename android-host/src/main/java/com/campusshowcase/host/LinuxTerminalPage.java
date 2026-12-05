package com.campusshowcase.host;

import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

final class LinuxTerminalPage extends SecondaryPage {
    private static final String ASSETS = "https://terminal.dimenlink.invalid/";
    private final PhoneAgent agent;
    private final WebView terminal;
    private final TextView status;
    private final java.util.concurrent.ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
    private final String session = UUID.randomUUID().toString();
    private int rows = 24, cols = 80;
    private boolean resize = true, connected, detached;
    private String token;

    LinuxTerminalPage(Context context, GlassUi glass, PhoneAgent agent, Runnable back) {
        super(context, glass, context.getString(R.string.terminal_title), back);
        this.agent = agent;
        viewport.setVisibility(GONE);
        var content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        stage.addView(content, new FrameLayout.LayoutParams(-1, -1));
        status = new TextView(context);
        glass.text(status, 13, 0xff163b35);
        int pad = Math.round(10 * getResources().getDisplayMetrics().density);
        status.setPadding(pad, pad, pad, pad);
        content.addView(status);
        terminal = new WebView(context);
        terminal.setBackgroundColor(Color.rgb(17, 28, 37));
        terminal.getSettings().setJavaScriptEnabled(true);
        terminal.getSettings().setAllowFileAccess(false);
        terminal.getSettings().setAllowContentAccess(false);
        terminal.addJavascriptInterface(new ConsoleInput(), "DimenTerminal");
        terminal.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) { return true; }
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String path = uri.getLastPathSegment();
                if ("terminal.dimenlink.invalid".equals(uri.getHost()) && path != null) {
                    String mime = switch (path) {
                        case "index.html" -> "text/html";
                        case "xterm.css", "console.css" -> "text/css";
                        case "xterm.js", "addon-fit.js", "console.js" -> "text/javascript";
                        default -> "";
                    };
                    if (!mime.isEmpty()) try {
                        return new WebResourceResponse(mime, "UTF-8", getResources().getAssets().open("terminal/" + path));
                    } catch (IOException error) { android.util.Log.w("Terminal", "Loading terminal asset", error); }
                }
                return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                        java.util.Map.of(), new ByteArrayInputStream(new byte[0]));
            }
        });
        content.addView(terminal, new LayoutParams(-1, 0, 1));
        var keys = new LinearLayout(context);
        content.addView(keys, new LayoutParams(-1, -2));
        key(keys, glass, "Esc", () -> enqueue("\u001b"));
        key(keys, glass, "Tab", () -> enqueue("\t"));
        key(keys, glass, "Ctrl+C", () -> enqueue("\u0003"));
        key(keys, glass, "↑", () -> enqueue("\u001b[A"));
        key(keys, glass, "↓", () -> enqueue("\u001b[B"));
        key(keys, glass, context.getString(R.string.terminal_retry), () -> worker.execute(this::connect));
        terminal.loadUrl(ASSETS + "index.html");
    }

    private void key(LinearLayout parent, GlassUi glass, String title, Runnable action) {
        var text = new TextView(getContext());
        text.setText(title);
        text.setGravity(android.view.Gravity.CENTER);
        text.setMinHeight(AppTheme.touchSize(getContext()));
        glass.text(text, 13, 0xff163b35);
        var key = glass.settingsPanel(14, 0xa2ffffff);
        key.addView(text, new FrameLayout.LayoutParams(-1, -1));
        key.setFocusable(true);
        key.setOnClickListener(view -> action.run());
        HostMotion.press(key);
        var slot = new LayoutParams(0, AppTheme.touchSize(getContext()), 1);
        slot.setMarginEnd(Math.round(4 * getResources().getDisplayMetrics().density));
        parent.addView(key, slot);
    }

    private synchronized void enqueue(String input) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        if (!detached && pending.size() + bytes.length <= 65536) pending.write(bytes, 0, bytes.length);
    }

    private final class ConsoleInput {
        @JavascriptInterface public void input(String data) { enqueue(data); }
        @JavascriptInterface public void ready() { if (!worker.isShutdown()) worker.execute(LinuxTerminalPage.this::connect); }
        @JavascriptInterface public void size(int height, int width) {
            synchronized (LinuxTerminalPage.this) {
                rows = height;
                cols = width;
                resize = true;
            }
        }
    }

    private void notifyStatus(int message) {
        post(() -> { if (isAttachedToWindow()) status.setText(message); });
    }

    private void connect() {
        if (connected) return;
        notifyStatus(R.string.terminal_connecting);
        try {
            token = agent.secret("linux");
            if (token == null || token.isEmpty()) throw new IOException("Linux has not been set up");
            var open = PhoneClient.object("action", "open", "session", session);
            synchronized (this) {
                pending.reset();
                open.put("rows", rows).put("cols", cols);
            }
            request(open);
            connected = true;
            notifyStatus(R.string.terminal_connected);
            post(() -> { if (isAttachedToWindow()) terminal.evaluateJavascript("window.resetConsole?.()", null); });
            worker.schedule(this::pump, 0, TimeUnit.MILLISECONDS);
        } catch (Exception error) { notifyStatus(R.string.terminal_unavailable); }
    }

    private void pump() {
        synchronized (this) { if (detached) return; }
        try {
            byte[] data;
            var exchange = PhoneClient.object("action", "exchange", "session", session);
            synchronized (this) {
                data = pending.toByteArray();
                if (data.length > 8192) data = Arrays.copyOf(data, 8192);
                if (resize) exchange.put("rows", rows).put("cols", cols);
                resize = false;
            }
            if (data.length > 0) exchange.put("input", Base64.encodeToString(data, Base64.NO_WRAP));
            var response = request(exchange);
            int written = response.optInt("written");
            if (written > 0) synchronized (this) {
                byte[] queued = pending.toByteArray();
                pending.reset();
                pending.write(queued, written, queued.length - written);
            }
            String output = response.optString("output");
            if (!output.isEmpty()) post(() -> {
                if (isAttachedToWindow())
                    terminal.evaluateJavascript("window.consoleOutput?.(" + JSONObject.quote(output) + ")", null);
            });
            if (response.optBoolean("closed")) {
                connected = false;
                notifyStatus(R.string.terminal_closed);
                return;
            }
            worker.schedule(this::pump, output.isEmpty() ? 70 : 12, TimeUnit.MILLISECONDS);
        } catch (Exception error) {
            connected = false;
            notifyStatus(R.string.terminal_unavailable);
        }
    }

    private JSONObject request(JSONObject message) throws Exception {
        var url = URI.create(PhoneAgent.LINUX_ENDPOINT).resolve("/terminal").toURL();
        var connection = (HttpURLConnection) url.openConnection(java.net.Proxy.NO_PROXY);
        try {
            connection.setConnectTimeout(1800);
            connection.setReadTimeout(2500);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Content-Type", "application/json");
            byte[] body = message.toString().getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(body.length);
            try (var stream = connection.getOutputStream()) { stream.write(body); }
            try (var stream = connection.getInputStream()) {
                return new JSONObject(new String(CharacterCardFile.read(stream, 65536), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    @Override protected void onDetachedFromWindow() {
        synchronized (this) { detached = true; }
        worker.execute(() -> {
            if (token != null && !token.isEmpty()) try {
                request(PhoneClient.object("action", "close", "session", session));
            } catch (Exception error) { android.util.Log.d("Terminal", "Terminal disconnected", error); }
        });
        worker.shutdown();
        terminal.removeJavascriptInterface("DimenTerminal");
        terminal.stopLoading();
        ((android.view.ViewGroup) terminal.getParent()).removeView(terminal);
        terminal.destroy();
        super.onDetachedFromWindow();
    }
}
