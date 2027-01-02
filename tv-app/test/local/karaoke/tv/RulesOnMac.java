package local.karaoke.tv;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Answers rules.test.js: one line of JSON in, one line out. */
final class RulesOnMac {
    public static void main(String[] args) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, "UTF-8"));
        PrintStream out = new PrintStream(System.out, false, "UTF-8");
        Queue queue = new Queue();
        for (String line; (line = in.readLine()) != null; ) {
            Map<?, ?> step = (Map<?, ?>) Json.parse(line);
            Object result = null;
            List<Queue.Song> order = queue.upcoming();
            int at = step.get("at") == null ? 0 : ((Double) step.get("at")).intValue();
            String id = at < order.size() ? order.get(at).id : "none";
            switch ((String) step.get("op")) {
                case "new": queue = new Queue(); break;
                case "add":
                    Queue.Song song = queue.add("v", "t", (String) step.get("name"), (String) step.get("owner"));
                    result = song == null ? null : song.no;
                    break;
                case "move": result = queue.move(id, ((Double) step.get("by")).intValue()); break;
                case "remove": result = queue.remove(id, (String) step.get("owner")); break;
                case "next": result = queue.advance(step.get("right") == Boolean.TRUE && queue.current != null ? queue.current.id : "other"); break;
                case "reload": queue = Queue.fromJson(Json.parse(Json.write(queue.toJson()))); break;
                case "link": result = Queue.videoId(step.get("link")); break;
                case "json":
                    try { result = Json.parse((String) step.get("text")); } catch (IllegalArgumentException e) { result = "refused"; }
                    break;
                default: throw new IllegalArgumentException(line);
            }
            List<Object> numbers = new ArrayList<>();
            for (Queue.Song song : queue.upcoming()) numbers.add(song.no);
            Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("result", result);
            answer.put("current", queue.current == null ? null : queue.current.no);
            answer.put("queue", numbers);
            answer.put("turn", queue.turn);
            out.println(Json.write(answer));
        }
        out.flush();
    }
}
