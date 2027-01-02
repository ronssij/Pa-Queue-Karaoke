package local.karaoke.tv;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.URL;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Shows the TV page of karaoke. Karaoke runs on a computer that this app finds, or on this TV itself.
 * The app also keeps the screen on and lets sound start without a click.
 */
public class MainActivity extends Activity {
    private static final String TAG = "karaoke";
    private static final int CHECK_MS = 3000;
    private static final int HELP_AFTER_MS = 5000;

    private static final int PORT = 3000;
    private static final String HERE = "http://localhost:" + PORT;

    private static Tunnel tunnel; // shared, because a restarted screen can overlap the old one
    private static KaraokeServer server; // shared too, and runs until Android ends the app

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private WebView web;
    private View search;
    private TextView title;
    private View help;
    private TextView message;
    private final Runnable showHelp = () -> {
        title.setText("Looking for karaoke");
        help.setVisibility(View.VISIBLE);
        help.requestFocus();
    };

    // Announced or typed addresses, newest first. All are tried: one may be a computer that has since left.
    private final List<String> found = new CopyOnWriteArrayList<>();
    private volatile String loaded; // address whose TV page is on screen
    private String page = "";       // the same Mac, as the web view reaches it
    private volatile Thread checker;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Otherwise the keyboard pops up over the search screen at every start.
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        prefs = getPreferences(MODE_PRIVATE);
        nsd = getSystemService(NsdManager.class);
        web = webView();
        search = searchScreen();
        FrameLayout root = new FrameLayout(this);
        root.addView(web);
        root.addView(search);
        setContentView(root);
        showSearch();
    }

    @Override
    protected void onStart() {
        super.onStart();
        web.onResume();
        discover();
        checker = new Thread(this::keepConnected);
        checker.start();
    }

    @Override
    protected void onStop() {
        checker.interrupt();
        checker = null;
        try { nsd.stopServiceDiscovery(discovery); } catch (IllegalArgumentException e) { /* it never started */ }
        web.onPause(); // silences the song when leaving the app
        CookieManager.getInstance().flush(); // the pairing
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(showHelp);
        web.destroy();
        super.onDestroy();
    }

    /** Back first closes the singer panel on the page. With no panel open it leaves the app. */
    @Override
    public void onBackPressed() {
        if (loaded == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("window.hidePanel ? hidePanel() : false", hidden -> {
            if (!"true".equals(hidden)) super.onBackPressed();
        });
    }

    // --- finding the Mac ---------------------------------------------------

    /**
     * Runs while the app is on screen. The current address is kept as long as it
     * answers, so a second server on the Wi-Fi cannot take over. A server restart
     * at the same address needs nothing here: the page reconnects by itself.
     */
    private void keepConnected() {
        boolean here = prefs.getBoolean("here", false); // nothing sets this yet: step 3 of the TV-only plan
        while (checker == Thread.currentThread()) {
            String next;
            if (here) {
                next = runHere() ? HERE : null;
            } else {
                String current = loaded != null ? loaded : prefs.getString("server", null);
                next = answers(current) ? current : firstAnswering(found);
            }
            if (next != null && !next.equals(loaded)) ui.post(() -> open(next));
            try { Thread.sleep(CHECK_MS); } catch (InterruptedException e) { return; }
        }
    }

    /** Starts karaoke on this TV, once. False if it can't start, which is tried again. */
    private boolean runHere() {
        synchronized (MainActivity.class) {
            if (server != null) return true;
            try {
                KaraokeServer fresh = new KaraokeServer(PORT, getFilesDir(), getApplicationContext().getAssets()::open, new File(getPackageCodePath()));
                fresh.start();
                server = fresh;
                Log.i(TAG, "karaoke runs on this TV at " + fresh.guestUrl());
                return true;
            } catch (IOException e) {
                Log.w(TAG, "can't run karaoke here: " + e);
                return false;
            }
        }
    }

    private static String firstAnswering(List<String> servers) {
        for (String server : servers) if (answers(server)) return server;
        return null;
    }

    private static boolean answers(String server) {
        if (server == null) return false;
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection) new URL(server + "/qr.svg").openConnection();
            http.setConnectTimeout(2000);
            http.setReadTimeout(2000);
            return http.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (http != null) http.disconnect();
        }
    }

    private void discover() {
        discovery = new NsdManager.DiscoveryListener() {
            @Override public void onServiceFound(NsdServiceInfo service) { resolve(service, 3); }
            @Override public void onServiceLost(NsdServiceInfo service) { }
            @Override public void onDiscoveryStarted(String type) { }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int error) { Log.w(TAG, "discovery failed " + error); }
            @Override public void onStopDiscoveryFailed(String type, int error) { }
        };
        nsd.discoverServices("_karaoke._tcp", NsdManager.PROTOCOL_DNS_SD, discovery);
    }

    /** Android resolves one service at a time and fails the rest, hence the retries. */
    private void resolve(NsdServiceInfo service, int tries) {
        nsd.resolveService(service, new NsdManager.ResolveListener() {
            @Override public void onServiceResolved(NsdServiceInfo info) {
                Log.i(TAG, "found " + info.getHost() + " port " + info.getPort());
                if (info.getHost() instanceof Inet4Address) {
                    found.add(0, "http://" + info.getHost().getHostAddress() + ":" + info.getPort());
                }
            }
            @Override public void onResolveFailed(NsdServiceInfo info, int error) {
                Log.w(TAG, "resolve failed " + error);
                if (tries > 1) ui.postDelayed(() -> resolve(service, tries - 1), 2000);
            }
        });
    }

    // --- screens -----------------------------------------------------------

    private void open(String server) {
        if (isDestroyed() || server.equals(loaded)) return;
        Log.i(TAG, "opening " + server);
        loaded = server;
        ui.removeCallbacks(showHelp);
        if (server.equals(HERE)) {
            page = HERE;
        } else {
            prefs.edit().putString("server", server).apply();
            page = throughTunnel(server);
        }
        web.loadUrl(page + "/tv");
        search.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
        web.requestFocus();
    }

    private static String throughTunnel(String server) {
        Uri mac = Uri.parse(server);
        try {
            if (tunnel == null || tunnel.port != mac.getPort()) tunnel = new Tunnel(mac.getPort());
            tunnel.sendTo(mac.getHost());
            return "http://localhost:" + tunnel.port;
        } catch (IOException e) {
            Log.w(TAG, "no tunnel, some songs will be refused: " + e);
            return server;
        }
    }

    private void showSearch() {
        loaded = null;
        web.setVisibility(View.INVISIBLE);
        search.setVisibility(View.VISIBLE);
        // Karaoke usually answers within a second or two, so the help waits.
        title.setText("Pa Queue ka?");
        help.setVisibility(View.GONE);
        ui.removeCallbacks(showHelp);
        ui.postDelayed(showHelp, HELP_AFTER_MS);
    }

    private WebView webView() {
        WebView view = new WebView(this);
        view.setBackgroundColor(Color.rgb(0x12, 0x26, 0xd4));
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUserAgentString(settings.getUserAgentString() + " LocalKaraokeTV"); // tv.html looks for this
        view.setWebViewClient(new WebViewClient() {
            // Stay on the Mac's page: a followed YouTube link could not be left with the remote.
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest request) {
                return request.isForMainFrame() && !request.getUrl().toString().startsWith(page + "/");
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest request) {
                return withoutAds(request);
            }
            @Override public void onReceivedError(WebView v, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) showSearch(); // keepConnected opens it again once it answers
            }
            // A TV short of memory may kill the page during a long evening. Start again rather than crash.
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                Log.w(TAG, "page was killed, restarting");
                recreate();
                return true;
            }
        });
        view.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage line) {
                Log.i(TAG, "page: " + line.message());
                return true;
            }
        });
        return view;
    }

    /** Puts adblock.js in front of YouTube's player script. Null, as in normal builds, loads the script unchanged. */
    private WebResourceResponse withoutAds(WebResourceRequest request) {
        Uri url = request.getUrl();
        String path = String.valueOf(url.getPath());
        if (!"www.youtube.com".equals(url.getHost()) || !path.startsWith("/s/player/") || !path.endsWith("/base.js")) return null;
        try {
            InputStream blocker = getAssets().open("adblock.js"); // missing from normal builds
            HttpURLConnection http = (HttpURLConnection) new URL(url.toString()).openConnection();
            http.setConnectTimeout(5000);
            http.setReadTimeout(10000);
            if (http.getResponseCode() != 200) return null;
            Log.i(TAG, "ad blocker on");
            return new WebResourceResponse("text/javascript", "utf-8", new SequenceInputStream(blocker, http.getInputStream()));
        } catch (IOException e) {
            return null;
        }
    }

    private View searchScreen() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(96, 48, 96, 48);
        box.setBackgroundColor(Color.rgb(0x12, 0x26, 0xd4));
        title = text("", 40);
        box.addView(title);

        LinearLayout more = new LinearLayout(this);
        more.setOrientation(LinearLayout.VERTICAL);
        more.setGravity(Gravity.CENTER);
        more.addView(text("Open karaoke on the computer. The TV and the computer need the same Wi-Fi.", 20));

        EditText address = new EditText(this);
        address.setHint("Or type the address, like 192.168.1.20:3000");
        address.setHintTextColor(Color.rgb(0xcc, 0xd2, 0xff));
        address.setTextColor(Color.WHITE);
        address.setTextSize(20);
        address.setGravity(Gravity.CENTER);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_GO);
        address.setOnEditorActionListener((view, action, event) -> {
            Uri typed = Uri.parse("http://" + view.getText().toString().trim().replaceFirst("^https?://", ""));
            if (typed.getHost() == null || typed.getHost().isEmpty()) return false;
            String server = "http://" + typed.getHost() + ":" + (typed.getPort() > 0 ? typed.getPort() : 3000);
            found.add(0, server);
            message.setText("Trying " + server.replace("http://", "") + ". If nothing happens, check the address.");
            return false; // lets the keyboard close
        });
        more.addView(address, new LinearLayout.LayoutParams(900, LinearLayout.LayoutParams.WRAP_CONTENT));
        message = text("", 18);
        more.addView(message);
        help = more;
        box.addView(help);
        return box;
    }

    private TextView text(String words, int size) {
        TextView view = new TextView(this);
        view.setText(words);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        view.setGravity(Gravity.CENTER);
        view.setPadding(0, 0, 0, 32);
        return view;
    }
}
