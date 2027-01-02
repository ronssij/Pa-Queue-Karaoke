package local.karaoke.tv;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Strict JSON as Map, List, String, Double, Boolean and null. Android has its own reader, but it exists only
 * on Android and accepts malformed input. This one is tested on the computer exactly as it runs on the TV.
 */
final class Json {
    private static final int MAX_DEPTH = 20; // input comes from phones, and deep nesting would overflow the stack

    private final String text;
    private int at;
    private int depth;

    private Json(String text) { this.text = text; }

    /** Throws IllegalArgumentException for anything that is not JSON. */
    static Object parse(String text) {
        Json json = new Json(text);
        Object value = json.value();
        if (json.peek() != 0 || json.at < text.length()) throw json.bad();
        return value;
    }

    private IllegalArgumentException bad() { return new IllegalArgumentException("Not JSON at " + at); }

    /** The next character after any space, or 0 at the end. */
    private char peek() {
        while (at < text.length() && " \t\r\n".indexOf(text.charAt(at)) >= 0) at++;
        return at < text.length() ? text.charAt(at) : 0;
    }

    private boolean take(char c) {
        if (peek() != c) return false;
        at++;
        return true;
    }

    private void need(char c) { if (!take(c)) throw bad(); }

    private Object value() {
        if (++depth > MAX_DEPTH) throw bad();
        Object value;
        switch (peek()) {
            case '{': value = object(); break;
            case '[': value = array(); break;
            case '"': value = string(); break;
            case 't': value = word("true", true); break;
            case 'f': value = word("false", false); break;
            case 'n': value = word("null", null); break;
            default: value = number();
        }
        depth--;
        return value;
    }

    private Object word(String word, Object value) {
        if (!text.startsWith(word, at)) throw bad();
        at += word.length();
        return value;
    }

    private Map<String, Object> object() {
        Map<String, Object> map = new LinkedHashMap<>();
        need('{');
        if (take('}')) return map;
        do {
            if (peek() != '"') throw bad();
            String key = string();
            need(':');
            map.put(key, value());
        } while (take(','));
        need('}');
        return map;
    }

    private List<Object> array() {
        List<Object> list = new ArrayList<>();
        need('[');
        if (take(']')) return list;
        do list.add(value()); while (take(','));
        need(']');
        return list;
    }

    private String string() {
        StringBuilder out = new StringBuilder();
        at++;
        while (true) {
            if (at >= text.length()) throw bad();
            char c = text.charAt(at++);
            if (c == '"') return out.toString();
            if (c < ' ') throw bad();
            if (c != '\\') { out.append(c); continue; }
            if (at >= text.length()) throw bad();
            char escape = text.charAt(at++);
            int plain = "\"\\/bfnrt".indexOf(escape);
            if (plain >= 0) { out.append("\"\\/\b\f\n\r\t".charAt(plain)); continue; }
            if (escape != 'u' || at + 4 > text.length()) throw bad();
            int code = 0;
            for (int i = 0; i < 4; i++) {
                int digit = "0123456789abcdef".indexOf(Character.toLowerCase(text.charAt(at++)));
                if (digit < 0) throw bad();
                code = code * 16 + digit;
            }
            out.append((char) code);
        }
    }

    private Double number() {
        int from = at;
        while (at < text.length() && "+-.eE0123456789".indexOf(text.charAt(at)) >= 0) at++;
        String number = text.substring(from, at);
        if (!number.matches("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")) throw bad();
        return Double.valueOf(number);
    }

    static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(value, out);
        return out.toString();
    }

    private static void write(Object value, StringBuilder out) {
        if (value instanceof Map) {
            String comma = "";
            out.append('{');
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                out.append(comma);
                write(entry.getKey().toString(), out);
                out.append(':');
                write(entry.getValue(), out);
                comma = ",";
            }
            out.append('}');
        } else if (value instanceof List) {
            String comma = "";
            out.append('[');
            for (Object item : (List<?>) value) {
                out.append(comma);
                write(item, out);
                comma = ",";
            }
            out.append(']');
        } else if (value instanceof String) {
            out.append('"');
            for (char c : ((String) value).toCharArray()) {
                if (c == '"' || c == '\\') out.append('\\').append(c);
                else if (c < ' ') out.append("\\u00").append(c < 16 ? '0' : '1').append("0123456789abcdef".charAt(c % 16));
                else out.append(c);
            }
            out.append('"');
        } else if (value instanceof Double && (Double) value == Math.rint((Double) value) && Math.abs((Double) value) < 1e15) {
            out.append(((Double) value).longValue());
        } else {
            out.append(value); // Integer, Boolean, other numbers and null
        }
    }
}
