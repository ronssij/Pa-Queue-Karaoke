package local.karaoke.tv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Who sings next. The same rules as queue.js, which explains them: change both together.
 * tv-app/test.sh checks that they agree. Not safe for use by several threads at once.
 */
final class Queue {
    static final int MAX_WAITING = 20;

    static final class Song {
        String id, videoId, title, name, owner;
        int no;
    }

    Song current;
    final List<Song> waiting = new ArrayList<>(); // plays from the top
    final List<String> tvTokens = new ArrayList<>();
    int reserved;

    private void playNext() { current = waiting.isEmpty() ? null : waiting.remove(0); }

    /** Null when this phone already has the most songs allowed. */
    Song add(String videoId, String title, String name, String owner) {
        int mine = 0;
        for (Song song : waiting) if (song.owner.equals(owner)) mine++;
        if (mine >= MAX_WAITING) return null;
        Song song = new Song();
        song.id = UUID.randomUUID().toString();
        song.no = ++reserved;
        song.videoId = videoId;
        song.title = title;
        song.name = name;
        song.owner = owner;
        waiting.add(song);
        if (current == null) playNext();
        return song;
    }

    boolean remove(String id, String owner) {
        return waiting.removeIf(song -> song.id.equals(id) && song.owner.equals(owner));
    }

    boolean move(String id, int by) {
        int from = 0;
        while (from < waiting.size() && !waiting.get(from).id.equals(id)) from++;
        if (from == waiting.size()) return false;
        int to = Math.min(Math.max(from + by, 0), waiting.size() - 1);
        waiting.add(to, waiting.remove(from));
        return true;
    }

    /** The ID guards against a late or repeated report skipping the following song. */
    boolean advance(String id) {
        if (current == null || !current.id.equals(id)) return false;
        playNext();
        return true;
    }

    // --- links -------------------------------------------------------------

    private static final Pattern LINK = Pattern.compile("https?://[^\\s\\p{Z}\\uFEFF]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern PARTS = Pattern.compile("https?://([^/?#]*)([^?#]*)(?:\\?([^#]*))?.*", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");

    /** The video a pasted YouTube link points to, or null. */
    static String videoId(Object input) {
        if (!(input instanceof String)) return null;
        // Share sheets often add text around the link.
        Matcher found = LINK.matcher((String) input);
        Matcher url = PARTS.matcher(found.find() ? found.group() : "https://" + ((String) input).trim());
        if (!url.matches()) return null;
        String host = url.group(1).substring(url.group(1).lastIndexOf('@') + 1).replaceFirst(":\\d*$", "").toLowerCase(Locale.ROOT);
        String[] path = url.group(2).split("/");
        String id = null;
        switch (host) {
            case "youtu.be":
                if (path.length > 1) id = path[1];
                break;
            case "youtube.com": case "www.youtube.com": case "m.youtube.com": case "music.youtube.com":
                boolean inPath = path.length > 2 && (path[1].equals("shorts") || path[1].equals("embed") || path[1].equals("live"));
                id = inPath ? path[2] : firstV(url.group(3));
                break;
            default:
        }
        return id != null && VIDEO_ID.matcher(id).matches() ? id : null;
    }

    private static String firstV(String query) {
        if (query == null) return null;
        for (String part : query.split("&")) {
            if (!part.startsWith("v=")) continue;
            try { return java.net.URLDecoder.decode(part.substring(2), "UTF-8"); }
            catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) { return null; }
        }
        return null;
    }

    // --- saving, in the same shape as queue.json on a laptop -----------------

    Map<String, Object> toJson() {
        List<Object> queue = new ArrayList<>();
        for (Song song : waiting) queue.add(toJson(song));
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("current", current == null ? null : toJson(current));
        json.put("queue", queue);
        json.put("tvTokens", tvTokens);
        json.put("reserved", reserved);
        return json;
    }

    private static Map<String, Object> toJson(Song song) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("id", song.id);
        json.put("no", song.no);
        json.put("videoId", song.videoId);
        json.put("title", song.title);
        json.put("name", song.name);
        json.put("owner", song.owner);
        return json;
    }

    /** Throws a RuntimeException if this is not a saved queue. */
    static Queue fromJson(Object saved) {
        Map<?, ?> json = (Map<?, ?>) saved;
        Queue queue = new Queue();
        if (json.get("current") != null) queue.current = song(json.get("current"));
        for (Object song : (List<?>) json.get("queue")) queue.waiting.add(song(song));
        for (Object token : (List<?>) json.get("tvTokens")) queue.tvTokens.add((String) token);
        queue.reserved = number(json.get("reserved"));
        return queue;
    }

    private static int number(Object value) { return ((Double) value).intValue(); }

    private static Song song(Object saved) {
        Map<?, ?> json = (Map<?, ?>) saved;
        Song song = new Song();
        song.id = json.get("id").toString();
        song.no = number(json.get("no"));
        song.videoId = json.get("videoId").toString();
        song.title = json.get("title").toString();
        song.name = json.get("name").toString();
        song.owner = json.get("owner").toString();
        return song;
    }
}
