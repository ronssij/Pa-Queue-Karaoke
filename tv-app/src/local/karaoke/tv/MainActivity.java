package local.karaoke.tv;

import android.app.Activity;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableString;
import android.text.style.RelativeSizeSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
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
import android.widget.Button;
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
    private static final int HOLD_BACK_MS = 2000;

    private static final int PORT = 3000;
    private static final String HERE = "http://localhost:" + PORT;

    private static Tunnel tunnel; // shared, because a restarted screen can overlap the old one
    private static KaraokeServer server; // shared too. Runs only while the app is on screen

    private static final int R_HERE = 1, R_ELSEWHERE = 2; // view ids

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private NsdManager nsd;
    private NsdManager.DiscoveryListener discovery;
    private NsdManager.RegistrationListener announcement;
    private WebView web;
    private View question;
    private View search;
    private TextView title;
    private TextView advice;
    private EditText address;
    private TextView message;
    private final Runnable showHelp = () -> {
        if (question.getVisibility() == View.VISIBLE) return;
        boolean here = runsHere();
        title.setText(here ? "Karaoke can’t start on this TV" : "Looking for karaoke");
        advice.setText((here ? "Restart the TV, then open karaoke again."
            : "Open karaoke on the computer or the other TV. Both need the same Wi-Fi.")
            + "\nTo choose again where karaoke runs, hold Back for two seconds.");
        advice.setVisibility(View.VISIBLE);
        address.setVisibility(here ? View.GONE : View.VISIBLE);
        message.setVisibility(here ? View.GONE : View.VISIBLE);
        if (!here) address.requestFocus();
    };

    // Announced or typed addresses, newest first. All are tried: one may be a computer that has since left.
    private final List<String> found = new CopyOnWriteArrayList<>();
    private volatile String loaded; // address whose TV page is on screen
    private String page = "";       // the same Mac, as the web view reaches it
    private volatile Thread checker;
    private boolean held; // Back is being held down
    private boolean trimmed; // Android took memory back while the app was away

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
        question = questionScreen();
        FrameLayout root = new FrameLayout(this);
        root.addView(web);
        root.addView(search);
        root.addView(question);
        setContentView(root);
        showSearch();
    }

    @Override
    protected void onStart() {
        super.onStart();
        // The web view often stays blank after that, so start with a new one. The song playing now starts again.
        if (trimmed) { recreate(); return; }
        web.onResume();
        synchronized (MainActivity.class) { if (server != null) server.reopened(); }
        if (isAnswered()) connect();
        else ask();
    }

    private void connect() {
        question.setVisibility(View.GONE);
        if (loaded == null) showSearch();
        if (runsHere()) announce();
        else discover();
        checker = new Thread(this::keepConnected);
        checker.start();
    }

    private void disconnect() {
        if (checker != null) checker.interrupt();
        checker = null;
        if (discovery != null) {
            try { nsd.stopServiceDiscovery(discovery); } catch (IllegalArgumentException e) { /* it never started */ }
        }
        discovery = null;
        if (announcement != null) {
            try { nsd.unregisterService(announcement); } catch (IllegalArgumentException e) { /* it never started */ }
        }
        announcement = null;
    }

    @Override
    protected void onStop() {
        disconnect();
        // Android may freeze an app that isn't on screen. Phones would then wait for answers that never come.
        synchronized (MainActivity.class) { if (server != null) server.stop(); }
        web.onPause(); // silences the song when leaving the app
        CookieManager.getInstance().flush(); // the pairing
        super.onStop();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) trimmed = true;
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(showHelp);
        web.destroy();
        super.onDestroy();
    }

    /**
     * Back first closes the singer panel on the page. With no panel open it leaves the app, as the Home
     * button does, so the song goes on from the same place. Before Android 12, Back would close the screen.
     */
    @Override
    public void onBackPressed() {
        if (loaded == null) { moveTaskToBack(true); return; }
        web.evaluateJavascript("window.hidePanel ? hidePanel() : false", hidden -> {
            if (!"true".equals(hidden)) moveTaskToBack(true);
        });
    }

    /** Holding Back asks again where karaoke runs, unless someone is singing. */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && question.getVisibility() != View.VISIBLE) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) held = false;
                else if (!held && event.getEventTime() - event.getDownTime() >= HOLD_BACK_MS) {
                    held = true;
                    if (loaded == null) ask();
                    // The TV code page has no phase.
                    else web.evaluateJavascript("typeof phase === 'undefined' || phase === 'idle'", empty -> { if ("true".equals(empty)) ask(); });
                }
                if (event.getRepeatCount() > 0) return true;
            }
        }
        // Letting go after holding is not a press.
        if (held && event.getKeyCode() == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
            held = false;
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // --- where karaoke runs ------------------------------------------------

    /** A TV that has used a laptop before keeps doing so without being asked. */
    private boolean isAnswered() { return prefs.contains("here") || prefs.contains("server"); }

    private boolean runsHere() { return prefs.getBoolean("here", false); }

    private void ask() {
        disconnect();
        ui.removeCallbacks(showHelp);
        loaded = null;
        web.loadUrl("about:blank");
        web.setVisibility(View.INVISIBLE);
        search.setVisibility(View.GONE);
        question.setVisibility(View.VISIBLE);
        question.findViewById(runsHere() || !isAnswered() ? R_HERE : R_ELSEWHERE).requestFocus();
    }

    private void answer(boolean here) {
        prefs.edit().putBoolean("here", here).apply();
        // Both use the same port on this TV, so the other one has to let go of it first.
        synchronized (MainActivity.class) {
            if (here && tunnel != null) { tunnel.close(); tunnel = null; }
            if (!here && server != null) { server.stop(); server = null; }
        }
        connect();
    }

    // --- finding karaoke ---------------------------------------------------

    /**
     * Runs while the app is on screen. The current address is kept as long as it
     * answers, so a second server on the Wi-Fi cannot take over. A server restart
     * at the same address needs nothing here: the page reconnects by itself.
     */
    private void keepConnected() {
        Thread me = Thread.currentThread();
        boolean here = runsHere();
        while (checker == me) {
            String next;
            if (here) {
                next = runHere() ? HERE : null;
            } else {
                String current = loaded != null ? loaded : prefs.getString("server", null);
                next = answers(current) ? current : firstAnswering(found);
            }
            if (next != null && !next.equals(loaded)) ui.post(() -> { if (checker == me) open(next); });
            try { Thread.sleep(CHECK_MS); } catch (InterruptedException e) { return; }
        }
    }

    /** Starts karaoke on this TV if it isn't running. False if it can't start, which is tried again. */
    private boolean runHere() {
        synchronized (MainActivity.class) {
            if (!runsHere() || checker != Thread.currentThread()) return false; // the answer changed, or the app was left just now
            try {
                if (server == null) server = new KaraokeServer(PORT, getFilesDir(), getApplicationContext().getAssets()::open, new File(getPackageCodePath()));
                server.start();
                server.checkAddress();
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

    /** Lets other TVs find karaoke on this one, like a laptop does. */
    private void announce() {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Pa Queue ka? TV"); // Android adds a number if another TV has the same name
        info.setServiceType("_karaoke._tcp");
        info.setPort(PORT);
        announcement = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo service) { Log.i(TAG, "announced as " + service.getServiceName()); }
            @Override public void onRegistrationFailed(NsdServiceInfo service, int error) { Log.w(TAG, "not announced " + error); }
            @Override public void onServiceUnregistered(NsdServiceInfo service) { }
            @Override public void onUnregistrationFailed(NsdServiceInfo service, int error) { }
        };
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, announcement);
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
        advice.setVisibility(View.GONE);
        address.setVisibility(View.GONE);
        message.setVisibility(View.GONE);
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
        LinearLayout box = blueScreen();
        title = text("", 40);
        box.addView(title);
        advice = text("", 20);
        box.addView(advice);

        address = new EditText(this);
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
        box.addView(address, new LinearLayout.LayoutParams(900, LinearLayout.LayoutParams.WRAP_CONTENT));
        message = text("", 18);
        box.addView(message);
        return box;
    }

    private View questionScreen() {
        LinearLayout box = blueScreen();
        box.addView(text("Where should karaoke run?", 40));
        box.addView(choice(R_HERE, "On this TV", "Nothing else needed. Guests use their phones.", true));
        box.addView(choice(R_ELSEWHERE, "On a laptop or another TV", "This TV only shows the songs.", false));
        box.setVisibility(View.GONE);
        return box;
    }

    private View choice(int id, String name, String meaning, boolean here) {
        Button button = new Button(this);
        SpannableString label = new SpannableString(name + "\n" + meaning);
        label.setSpan(new RelativeSizeSpan(.65f), name.length(), label.length(), 0);
        button.setId(id);
        button.setText(label);
        button.setTextSize(28);
        button.setAllCaps(false);
        button.setTextColor(new ColorStateList(new int[][] {{android.R.attr.state_focused}, {}}, new int[] {Color.BLACK, Color.WHITE}));
        StateListDrawable back = new StateListDrawable();
        back.addState(new int[] {android.R.attr.state_focused}, rounded(Color.rgb(0xff, 0xe5, 0x00)));
        back.addState(new int[] {}, rounded(Color.rgb(0x06, 0x0d, 0x5e)));
        button.setBackground(back);
        button.setOnClickListener(view -> answer(here));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(520), LinearLayout.LayoutParams.WRAP_CONTENT);
        size.topMargin = dp(16);
        button.setPadding(dp(24), dp(16), dp(24), dp(16));
        button.setLayoutParams(size);
        return button;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(12));
        return shape;
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }

    private LinearLayout blueScreen() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(96, 48, 96, 48);
        box.setBackgroundColor(Color.rgb(0x12, 0x26, 0xd4));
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
