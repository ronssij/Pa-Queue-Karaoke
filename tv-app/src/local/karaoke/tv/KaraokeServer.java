package local.karaoke.tv;

import io.nayuki.qrcodegen.QrCode;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Karaoke without a laptop: the same addresses and answers as server.js, which the same tests check
 * (tv-app/test.sh). Nothing here is Android-only, so it can be tested on a computer.
 *
 * Every connection has its own thread and carries one request. "this" guards the queue and the passcode.
 */
final class KaraokeServer {
    /** Reads a file of public/ by name. Throws IOException if it is missing. */
    interface Pages { InputStream open(String name) throws IOException; }

    private static final int MAX_HEAD = 16384;
    private static final int MAX_BODY = 2048;
    private static final int MAX_NAME = 30;
    private static final int MAX_WRONG_CODES = 5;
    private static final int MIN_PASSCODE = 6;
    private static final int LOGIN_PAUSE_MS = 60000;
    // 100,000 took 7 seconds on a TCL Smart TV Pro. Android keeps the file private to the app, and guesses
    // over the network are limited, so a check that takes under a second is enough. Kept with each hash.
    private static final int HASH_ROUNDS = 10000;
    private static final int READ_MS = 10000;
    private static final int HEARTBEAT_MS = 25000;
    private static final int MAX_PER_DEVICE = 20; // a page uses two or three
    private static final int MAX_CONNECTIONS = 300;
    private static final String ALREADY_CHOSEN = "This karaoke already has a passcode. Reload the page to enter it.";
    private static final String HTML = "text/html; charset=utf-8";

    private final int port;
    private final Pages pages;
    private final File apk;
    private final File queueFile;
    private final File passcodeFile;
    private final SecureRandom random = new SecureRandom();

    private final Queue queue;
    private Lock lock; // null until a passcode is chosen
    private String code;
    private int wrongCodes;
    private String setupCode; // shown on the TV until a passcode is chosen
    private int wrongSetups;
    private int setupAsked; // goes up when a phone opens the page to choose the passcode
    private volatile ServerSocket listening; // null while stopped
    private String shownUrl; // in the latest state sent
    private int version; // goes up with every change, to wake the live updates
    private final Map<InetAddress, WrongLogins> wrongLogins = new HashMap<>();
    private final Object oneLogin = new Object();
    private final Map<InetAddress, Deque<Socket>> connections = new HashMap<>();
    private int open;

    private static final class Lock {
        byte[] salt, hash;
        int rounds;
        final List<String> tokens = new ArrayList<>();
    }

    private static final class WrongLogins { int count; long until; }

    private static final class HttpError extends Exception {
        final int status;
        HttpError(int status, String message) { super(message); this.status = status; }
    }

    /** Loads the saved evening. Fails if the passcode can't be read: starting without it would leave admin open to be claimed. */
    KaraokeServer(int port, File data, Pages pages, File apk) throws IOException {
        this.port = port;
        this.pages = pages;
        this.apk = apk;
        Files.createDirectories(data.toPath());
        queueFile = new File(data, "queue.json");
        passcodeFile = new File(data, "passcode.json");
        queue = loadQueue();
        if (queue.current == null && queue.waiting.isEmpty()) queue.reserved = 0; // a new night starts at number 1
        lock = loadPasscode();
        newCode();
        setupCode = fourDigits();
    }

    /** Returns once phones can connect. Does nothing if they already can. Fails if the port is taken. */
    void start() throws IOException {
        if (listening != null) return;
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(port), 50);
        listening = server;
        thread(() -> {
            while (true) {
                Socket socket;
                try { socket = server.accept(); } catch (IOException e) { return; }
                if (admit(socket)) thread(() -> serve(socket));
                else close(socket);
            }
        });
    }

    /** Frees the port and lets every phone go. The evening stays saved, and start() goes on with the same codes. */
    void stop() {
        ServerSocket server = listening;
        if (server == null) return;
        listening = null;
        try { server.close(); } catch (IOException e) { /* closed anyway */ }
        synchronized (connections) {
            for (Deque<Socket> device : connections.values()) for (Socket socket : device) close(socket);
        }
    }

    /** The app came back on screen. Only someone at the TV can do that, so it unlocks setup with a new code. */
    synchronized void reopened() {
        if (lock != null || wrongSetups < MAX_WRONG_CODES) return;
        setupCode = fourDigits();
        wrongSetups = 0;
        refresh();
    }

    synchronized String code() { return code; }

    /** Sends the new address if it changed. After switching on, a TV has none until it joins the Wi-Fi. */
    synchronized void checkAddress() { if (!guestUrl().equals(shownUrl)) refresh(); }

    private static void thread(Runnable work) {
        Thread thread = new Thread(work, "karaoke");
        thread.setDaemon(true);
        thread.start();
    }

    private static void close(Socket socket) {
        try { socket.close(); } catch (IOException e) { /* already gone */ }
    }

    // --- connections -------------------------------------------------------

    /** A device with too many connections loses its oldest, so it can't use up the TV's memory. */
    private boolean admit(Socket socket) {
        synchronized (connections) {
            if (listening == null) return false; // stopped just now
            Deque<Socket> mine = connections.computeIfAbsent(socket.getInetAddress(), a -> new ArrayDeque<>());
            if (mine.size() >= MAX_PER_DEVICE) close(mine.peekFirst()); // its thread then leaves the list
            if (mine.size() >= 2 * MAX_PER_DEVICE || open >= MAX_CONNECTIONS) return false;
            mine.addLast(socket);
            open++;
            return true;
        }
    }

    private void leave(Socket socket) {
        synchronized (connections) {
            Deque<Socket> mine = connections.get(socket.getInetAddress());
            mine.remove(socket);
            if (mine.isEmpty()) connections.remove(socket.getInetAddress());
            open--;
        }
    }

    private void serve(Socket socket) {
        try {
            socket.setSoTimeout(READ_MS);
            socket.setTcpNoDelay(true);
            Exchange exchange = Exchange.read(socket);
            if (exchange == null) return;
            handle(exchange);
            exchange.finish();
        } catch (IOException e) {
            // The phone left.
        } finally {
            close(socket);
            leave(socket);
        }
    }

    /** One request and its answer. */
    private static final class Exchange {
        final Socket socket;
        final InputStream in;
        String method, path;
        final Map<String, String> headers = new HashMap<>();
        final List<String> cookies = new ArrayList<>(); // to set
        boolean answered;

        private Exchange(Socket socket) throws IOException {
            this.socket = socket;
            in = new BufferedInputStream(socket.getInputStream());
        }

        /** Null if this is not HTTP. */
        static Exchange read(Socket socket) throws IOException {
            Exchange exchange = new Exchange(socket);
            StringBuilder head = new StringBuilder();
            while (head.length() < 4 || head.charAt(head.length() - 1) != '\n' || !head.substring(head.length() - 4).equals("\r\n\r\n")) {
                int c = exchange.in.read();
                if (c < 0 || head.length() >= MAX_HEAD) return null;
                head.append((char) c);
            }
            String[] lines = head.toString().split("\r\n");
            String[] request = lines[0].split(" ");
            if (request.length != 3) return null;
            exchange.method = request[0];
            exchange.path = request[1].split("\\?", 2)[0];
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) exchange.headers.put(lines[i].substring(0, colon).toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
            }
            return exchange;
        }

        /** Only the device karaoke runs on. */
        boolean isThisDevice() { return socket.getInetAddress().isLoopbackAddress(); }

        String cookie(String name) {
            for (String part : headers.getOrDefault("cookie", "").split(";")) {
                String[] pair = part.trim().split("=", -1);
                if (pair.length == 2 && pair[0].equals(name)) return pair[1];
            }
            return null;
        }

        void setCookie(String name, String value) {
            cookies.add(name + "=" + value + "; HttpOnly; SameSite=Strict; Path=/; Max-Age=31536000");
        }

        /** Insisting on JSON keeps other websites from sending changes: browsers ask first, and get no permission. */
        Map<?, ?> json() throws IOException, HttpError {
            if (!headers.getOrDefault("content-type", "").startsWith("application/json")) throw new HttpError(415, "Send JSON.");
            int length;
            try { length = Integer.parseInt(headers.getOrDefault("content-length", "")); }
            catch (NumberFormatException e) { throw new HttpError(411, "Send the length."); }
            if (length > MAX_BODY) throw new HttpError(413, "That is too long.");
            byte[] body = new byte[Math.max(length, 0)];
            for (int at = 0, n; at < body.length; at += n) {
                n = in.read(body, at, body.length - at);
                if (n < 0) throw new IOException("The phone left.");
            }
            try { return (Map<?, ?>) Json.parse(new String(body, StandardCharsets.UTF_8)); }
            catch (IllegalArgumentException | ClassCastException e) { throw new HttpError(400, "Send JSON."); }
        }

        void head(int status, String type, String cache, String more) throws IOException {
            answered = true;
            StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append(" -\r\n")
                .append("content-type: ").append(type).append("\r\ncache-control: ").append(cache).append("\r\nconnection: close\r\n").append(more);
            for (String cookie : cookies) head.append("set-cookie: ").append(cookie).append("\r\n");
            socket.getOutputStream().write(head.append("\r\n").toString().getBytes(StandardCharsets.UTF_8));
        }

        void send(int status, String type, String cache, byte[] body) throws IOException {
            head(status, type, cache, "content-length: " + body.length + "\r\n");
            socket.getOutputStream().write(body);
        }

        void json(int status, Map<String, ?> data) throws IOException {
            send(status, "application/json", "no-store", Json.write(data).getBytes(StandardCharsets.UTF_8));
        }

        /** Closing with part of the request unread would throw the answer away, so read a little more first. */
        void finish() throws IOException {
            socket.shutdownOutput();
            socket.setSoTimeout(1000);
            byte[] rest = new byte[4096];
            for (int i = 0; i < 16 && in.read(rest) >= 0; i++) { /* skip */ }
        }
    }

    // --- network -----------------------------------------------------------

    private static final Pattern VIRTUAL = Pattern.compile("^(tun|tap|ppp|utun|bridge|docker|vmnet|rmnet|dummy|p2p)");

    private static List<InetAddress> addresses(boolean reachable) {
        List<InetAddress> found = new ArrayList<>();
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (reachable && (!network.isUp() || network.isLoopback() || VIRTUAL.matcher(network.getName()).find())) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (address instanceof Inet4Address && !(reachable && address.isLinkLocalAddress())) found.add(address);
                }
            }
        } catch (IOException e) { /* no network right now */ }
        return found;
    }

    /** What guests open. Looked up each time because the address can change. */
    String guestUrl() {
        List<InetAddress> found = addresses(true);
        return "http://" + (found.isEmpty() ? "localhost" : found.get(0).getHostAddress()) + ":" + port;
    }

    /** Refusing unknown Host headers stops a website from reaching this server through a visitor's browser. */
    private boolean knownHost(String host) {
        if (("localhost:" + port).equals(host)) return true;
        for (InetAddress address : addresses(false)) if ((address.getHostAddress() + ":" + port).equals(host)) return true;
        return false;
    }

    /** Fails if YouTube refuses the video. If YouTube can't be reached, the song gets a plain title. */
    private static String lookUpTitle(String videoId) throws HttpError {
        int status;
        HttpURLConnection http = null;
        try {
            http = (HttpURLConnection) new URL("https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D" + videoId).openConnection();
            http.setConnectTimeout(5000);
            http.setReadTimeout(5000);
            status = http.getResponseCode();
            if (status == 200) return ((Map<?, ?>) Json.parse(new String(readAll(http.getInputStream()), StandardCharsets.UTF_8))).get("title").toString();
        } catch (IOException | RuntimeException e) {
            return "YouTube video"; // queue the song without a title
        } finally {
            if (http != null) http.disconnect();
        }
        if (status == 400 || status == 401 || status == 403 || status == 404) {
            throw new HttpError(422, "YouTube won’t let this video play here. Try another version of the song.");
        }
        return "YouTube video";
    }

    private static byte[] readAll(InputStream from) throws IOException {
        try (InputStream in = from) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    // --- saving ------------------------------------------------------------

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    /** Written beside the old file and then renamed, so a power cut can't leave half a file. */
    private static void save(File file, Object data) throws IOException {
        File fresh = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(fresh)) {
            out.write(Json.write(data).getBytes(StandardCharsets.UTF_8));
            out.getFD().sync(); // a TV is often switched off at the wall
        }
        Files.move(fresh.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private synchronized void refresh() {
        version++;
        notifyAll();
    }

    private synchronized void saveQueue() {
        try { save(queueFile, queue.toJson()); } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private Queue loadQueue() throws IOException {
        if (!queueFile.exists()) return new Queue();
        String saved = read(queueFile);
        try { return Queue.fromJson(Json.parse(saved)); }
        catch (RuntimeException e) {
            Files.move(queueFile.toPath(), new File(queueFile.getPath() + ".broken").toPath(), StandardCopyOption.REPLACE_EXISTING);
            return new Queue();
        }
    }

    private Lock loadPasscode() throws IOException {
        if (!passcodeFile.exists()) return null;
        try {
            Map<?, ?> saved = (Map<?, ?>) Json.parse(read(passcodeFile));
            Lock lock = new Lock();
            lock.salt = bytes((String) saved.get("salt"));
            lock.hash = bytes((String) saved.get("hash"));
            lock.rounds = ((Double) saved.get("rounds")).intValue();
            for (Object token : (List<?>) saved.get("tokens")) lock.tokens.add((String) token);
            return lock;
        } catch (RuntimeException e) { throw new IOException("The saved passcode is unreadable.", e); }
    }

    private void savePasscode() throws IOException {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("salt", hex(lock.salt));
        data.put("hash", hex(lock.hash));
        data.put("rounds", lock.rounds);
        data.put("tokens", lock.tokens);
        save(passcodeFile, data);
    }

    /** Shown before it is saved, so the evening goes on even if the TV's storage is full. */
    private synchronized void changed() {
        refresh();
        saveQueue();
    }

    // --- secrets -----------------------------------------------------------

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    private static byte[] bytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        return out;
    }

    private byte[] randomBytes(int count) {
        byte[] out = new byte[count];
        random.nextBytes(out);
        return out;
    }

    private String newToken() { return hex(randomBytes(24)); }

    private synchronized void newCode() {
        String old = code;
        while (code == null || code.equals(old)) code = fourDigits();
        wrongCodes = 0;
    }

    private String fourDigits() { return String.format(Locale.ROOT, "%04d", random.nextInt(10000)); }

    private static byte[] hashOf(String passcode, byte[] salt, int rounds) {
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(passcode.toCharArray(), salt, rounds, 256)).getEncoded();
        } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
    }

    // --- who is asking -----------------------------------------------------

    private static String guestOf(Exchange exchange) {
        String guest = exchange.cookie("guest");
        return guest != null && guest.matches("[0-9a-f]{48}") ? guest : null;
    }

    private synchronized boolean controlsTv(Exchange exchange) {
        return exchange.isThisDevice() || queue.tvTokens.contains(exchange.cookie("tv"));
    }

    private synchronized boolean isAdmin(Exchange exchange) {
        return lock != null && lock.tokens.contains(exchange.cookie("admin"));
    }

    private void onlyAdmin(Exchange exchange) throws HttpError {
        if (!isAdmin(exchange)) throw new HttpError(403, "Enter the admin passcode first.");
    }

    // --- requests ----------------------------------------------------------

    private void handle(Exchange exchange) throws IOException {
        try {
            if (!knownHost(exchange.headers.get("host"))) throw new HttpError(403, "Unknown address.");
            route(exchange);
        } catch (HttpError e) {
            exchange.json(e.status, Collections.singletonMap("error", e.getMessage()));
        } catch (RuntimeException e) {
            e.printStackTrace();
            if (!exchange.answered) exchange.json(500, Collections.singletonMap("error", "Something broke on the server."));
        }
    }

    private void route(Exchange exchange) throws IOException, HttpError {
        if (exchange.method.equals("DELETE") && exchange.path.startsWith("/songs/")) { removeSong(exchange); return; }
        switch (exchange.method + " " + exchange.path) {
            case "GET /":
                if (guestOf(exchange) == null) exchange.setCookie("guest", newToken());
                page(exchange, "index.html", null);
                break;
            case "GET /tv": page(exchange, controlsTv(exchange) ? "tv.html" : "pair.html", null); break;
            case "GET /admin":
                if (isAdmin(exchange)) page(exchange, "admin.html", null);
                else if (hasPasscode()) page(exchange, "passcode.html", "enter");
                else if (exchange.isThisDevice()) page(exchange, "passcode.html", "choose");
                else {
                    synchronized (this) { setupAsked++; refresh(); }
                    page(exchange, "passcode.html", "choose setup");
                }
                break;
            case "GET /style.css": exchange.send(200, "text/css", "no-cache", readAll(pages.open("style.css"))); break;
            case "GET /videoke.js": exchange.send(200, "text/javascript; charset=utf-8", "no-cache", readAll(pages.open("videoke.js"))); break;
            case "GET /qr.svg": sendQr(exchange, guestUrl()); break;
            case "GET /setup.svg": setupQr(exchange); break;
            case "GET /tv.apk": sendApk(exchange); break;
            case "GET /events": events(exchange); break;
            case "GET /code": onlyAdmin(exchange); sendCode(exchange); break;
            case "POST /code": onlyAdmin(exchange); exchange.json(); newCode(); sendCode(exchange); break;
            case "POST /passcode": choosePasscode(exchange); break;
            case "POST /login": login(exchange); break;
            case "POST /pair": pair(exchange); break;
            case "POST /songs": addSong(exchange); break;
            case "POST /move": move(exchange); break;
            case "POST /remove": remove(exchange); break;
            case "POST /clear": clear(exchange); break;
            case "POST /next": next(exchange); break;
            default: throw new HttpError(404, "Not found.");
        }
    }

    private static void ok(Exchange exchange) throws IOException { exchange.json(200, Collections.emptyMap()); }

    private void page(Exchange exchange, String file, String mode) throws IOException {
        byte[] html = readAll(pages.open(file));
        if (mode != null) html = new String(html, StandardCharsets.UTF_8).replace("<body>", "<body class=\"" + mode + "\">").getBytes(StandardCharsets.UTF_8);
        exchange.send(200, HTML, "no-cache", html);
    }

    /** For installing on another TV. The app holds no secrets, and a new TV still needs the TV code. */
    private void sendApk(Exchange exchange) throws IOException, HttpError {
        if (!apk.exists()) throw new HttpError(404, "The TV app is not built yet. Run tv-app/build.sh.");
        exchange.head(200, "application/vnd.android.package-archive", "no-cache",
            "content-length: " + apk.length() + "\r\ncontent-disposition: attachment; filename=\"karaoke.apk\"\r\n");
        Files.copy(apk.toPath(), exchange.socket.getOutputStream());
    }

    private static void sendQr(Exchange exchange, String text) throws IOException {
        exchange.send(200, "image/svg+xml", "no-store", qrSvg(text).getBytes(StandardCharsets.UTF_8));
    }

    /** Opens the admin page with the setup code filled in. For the TV's own screen only. */
    private void setupQr(Exchange exchange) throws IOException, HttpError {
        String code = exchange.isThisDevice() ? setup() : null;
        if (code == null || code.isEmpty()) throw new HttpError(404, "Not found.");
        sendQr(exchange, guestUrl() + "/admin#" + code);
    }

    /** Null once there is a passcode. Empty after too many wrong codes. */
    private synchronized String setup() { return lock != null ? null : wrongSetups < MAX_WRONG_CODES ? setupCode : ""; }

    private static String qrSvg(String text) {
        QrCode qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM);
        int size = qr.size + 4; // the empty edge that scanners need
        StringBuilder dots = new StringBuilder();
        for (int y = 0; y < qr.size; y++) {
            for (int x = 0; x < qr.size; x++) if (qr.getModule(x, y)) dots.append('M').append(x + 2).append(' ').append(y + 2).append("h1v1h-1z");
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + size + " " + size + "\" shape-rendering=\"crispEdges\">"
            + "<path fill=\"#fff\" d=\"M0 0h" + size + "v" + size + "H0z\"/><path d=\"" + dots + "\"/></svg>";
    }

    // --- live updates ------------------------------------------------------

    /**
     * Each viewer's own thread waits here and writes the latest state, so a phone that stopped reading holds up
     * nobody else, and one that fell behind gets only the newest.
     */
    private void events(Exchange exchange) throws IOException {
        String owner = guestOf(exchange);
        exchange.head(200, "text/event-stream", "no-store", "");
        OutputStream out = exchange.socket.getOutputStream();
        exchange.socket.setSoTimeout(1);
        int seen = -1;
        long written = 0;
        while (true) {
            String data = null;
            synchronized (this) {
                if (seen == version) {
                    try { wait(1000); } catch (InterruptedException e) { return; }
                }
                if (seen != version) {
                    seen = version;
                    Map<String, Object> view = view(owner);
                    if (exchange.isThisDevice() && setup() != null) {
                        view.put("setup", setup());
                        view.put("setupAsked", setupAsked);
                    }
                    data = "data: " + Json.write(view) + "\n\n";
                }
            }
            long now = System.nanoTime() / 1000000;
            if (data == null && now - written > HEARTBEAT_MS) data = ":\n\n"; // keeps idle connections open
            if (data != null) {
                out.write(data.getBytes(StandardCharsets.UTF_8));
                written = now;
            }
            try { if (exchange.in.read() < 0) return; } catch (SocketTimeoutException e) { /* still there */ }
        }
    }

    private synchronized Map<String, Object> view(String owner) {
        List<Object> waiting = new ArrayList<>();
        for (Queue.Song song : queue.waiting) waiting.add(view(song, owner));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("current", queue.current == null ? null : view(queue.current, owner));
        view.put("queue", waiting);
        view.put("url", shownUrl = guestUrl());
        return view;
    }

    /** Leaves out the owner's secret. */
    private static Map<String, Object> view(Queue.Song song, String owner) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", song.id);
        view.put("no", song.no);
        view.put("videoId", song.videoId);
        view.put("title", song.title);
        view.put("name", song.name);
        view.put("mine", song.owner.equals(owner));
        return view;
    }

    // --- songs -------------------------------------------------------------

    private static String text(Object value) {
        return value == null ? "" : value.toString().replaceAll("^[\\s\\p{Z}\\uFEFF]+|[\\s\\p{Z}\\uFEFF]+$", "");
    }

    private void addSong(Exchange exchange) throws IOException, HttpError {
        Map<?, ?> body = exchange.json();
        String owner = guestOf(exchange);
        if (owner == null) throw new HttpError(400, "Reload this page, then add the song again.");
        String name = text(body.get("name"));
        if (name.length() > MAX_NAME) name = name.substring(0, MAX_NAME);
        if (name.isEmpty()) throw new HttpError(400, "Enter your name first.");
        String videoId = Queue.videoId(body.get("link"));
        if (videoId == null) throw new HttpError(400, "That isn’t a YouTube video link. In YouTube, tap Share, then Copy link.");
        String title = lookUpTitle(videoId); // may take seconds, so nobody else waits for it
        Map<String, Object> answer = new LinkedHashMap<>();
        synchronized (this) {
            Queue.Song song = queue.add(videoId, title, name, owner);
            if (song == null) throw new HttpError(409, "You have " + Queue.MAX_WAITING + " songs waiting. Remove one to add another.");
            changed();
            answer.put("title", title);
            answer.put("no", song.no);
        }
        exchange.json(201, answer);
    }

    private void removeSong(Exchange exchange) throws IOException, HttpError {
        String owner = guestOf(exchange);
        synchronized (this) {
            if (owner == null || !queue.remove(exchange.path.substring("/songs/".length()), owner)) {
                throw new HttpError(404, "That song is no longer in your queue.");
            }
            changed();
        }
        ok(exchange);
    }

    /** by: places to move, negative for sooner. Overshooting stops at the end of the queue. */
    private void move(Exchange exchange) throws IOException, HttpError {
        onlyAdmin(exchange);
        Map<?, ?> body = exchange.json();
        Object by = body.get("by");
        if (!(by instanceof Double) || (Double) by != Math.rint((Double) by)) throw new HttpError(400, "Say how far to move the song.");
        int places = (int) Math.max(-1000, Math.min(1000, (Double) by));
        synchronized (this) {
            if (!queue.move(String.valueOf(body.get("id")), places)) throw new HttpError(404, "That song is no longer waiting.");
            changed();
        }
        ok(exchange);
    }

    /** Drops the waiting songs. The one on stage plays on. */
    private void remove(Exchange exchange) throws IOException, HttpError {
        onlyAdmin(exchange);
        Object id = exchange.json().get("id");
        synchronized (this) {
            if (!queue.waiting.removeIf(song -> song.id.equals(id))) throw new HttpError(404, "That song is no longer waiting.");
            changed();
        }
        ok(exchange);
    }

    private void clear(Exchange exchange) throws IOException, HttpError {
        onlyAdmin(exchange);
        exchange.json();
        synchronized (this) {
            queue.waiting.clear();
            changed();
        }
        ok(exchange);
    }

    /** Used both when a song finishes and for the Skip button. */
    private void next(Exchange exchange) throws IOException, HttpError {
        if (!controlsTv(exchange) && !isAdmin(exchange)) throw new HttpError(403, "Only the TV or the admin can do that.");
        Object id = exchange.json().get("id");
        synchronized (this) { if (queue.advance(String.valueOf(id))) changed(); }
        ok(exchange);
    }

    // --- passcode and TV code ----------------------------------------------

    private synchronized boolean hasPasscode() { return lock != null; }

    /** Only once, and only with the code on the TV's screen, so a guest elsewhere can't get there first. */
    private void choosePasscode(Exchange exchange) throws IOException, HttpError {
        Map<?, ?> body = exchange.json();
        Object passcode = body.get("passcode");
        synchronized (this) {
            if (lock != null) throw new HttpError(403, ALREADY_CHOSEN);
            if (!exchange.isThisDevice()) checkSetupCode(body.get("code"));
        }
        if (!(passcode instanceof String) || ((String) passcode).length() < MIN_PASSCODE) {
            throw new HttpError(400, "Use at least " + MIN_PASSCODE + " characters.");
        }
        Lock fresh = new Lock();
        fresh.salt = randomBytes(16);
        fresh.rounds = HASH_ROUNDS;
        fresh.hash = hashOf((String) passcode, fresh.salt, fresh.rounds);
        synchronized (this) {
            if (lock != null) throw new HttpError(403, ALREADY_CHOSEN);
            lock = fresh;
            signIn(exchange);
            refresh(); // the TV stops showing the setup code
        }
        ok(exchange);
    }

    private synchronized void checkSetupCode(Object given) throws HttpError {
        if (wrongSetups >= MAX_WRONG_CODES) throw new HttpError(429, "Too many wrong codes. Leave karaoke on the TV and open it again for a new one.");
        if (setupCode.equals(given)) return;
        if (++wrongSetups == MAX_WRONG_CODES) refresh();
        throw new HttpError(403, "Wrong code. Check the one on the TV.");
    }

    private synchronized void signIn(Exchange exchange) throws IOException {
        String token = newToken();
        lock.tokens.add(token);
        savePasscode();
        exchange.setCookie("admin", token);
    }

    private void login(Exchange exchange) throws IOException, HttpError {
        Object given = exchange.json().get("passcode");
        InetAddress from = exchange.socket.getInetAddress();
        synchronized (oneLogin) { // one at a time, or many guesses sent together would all count as the first
            long now = System.nanoTime() / 1000000;
            WrongLogins wrong = wrongLogins.get(from);
            if (wrong == null || wrong.until < now) wrong = new WrongLogins();
            if (wrong.count >= MAX_WRONG_CODES) throw new HttpError(429, "Too many wrong passcodes. Wait a minute, then try again.");
            Lock lock;
            synchronized (this) { lock = this.lock; }
            if (lock == null || !MessageDigest.isEqual(hashOf(given == null ? "" : given.toString(), lock.salt, lock.rounds), lock.hash)) {
                wrong.count++;
                wrong.until = now + LOGIN_PAUSE_MS;
                wrongLogins.put(from, wrong);
                throw new HttpError(403, "Wrong passcode.");
            }
            wrongLogins.remove(from);
        }
        signIn(exchange);
        ok(exchange);
    }

    private void sendCode(Exchange exchange) throws IOException { exchange.json(200, Collections.singletonMap("code", code())); }

    private void pair(Exchange exchange) throws IOException, HttpError {
        Object given = exchange.json().get("code");
        synchronized (this) {
            if (wrongCodes >= MAX_WRONG_CODES) throw new HttpError(429, "Too many wrong codes. Make a new one on the admin page.");
            if (!code.equals(given)) {
                wrongCodes++;
                throw new HttpError(403, "Wrong code. Check the admin page for the current one.");
            }
            wrongCodes = 0;
            String token = newToken();
            queue.tvTokens.add(token);
            saveQueue();
            exchange.setCookie("tv", token);
        }
        ok(exchange);
    }
}
