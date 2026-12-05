package com.campusshowcase.host;

import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads complete rows from the same JSON object used for final validation. */
final class StoryLineStream implements PhoneProviders.Delta {
    interface Prefix { void accept(JSONObject draft, int plannedLines) throws Exception; }

    private static final Pattern LINES = Pattern.compile("\"lines\"\\s*:\\s*\\[");
    private final Prefix callback;
    private final StringBuilder text = new StringBuilder();
    private final JSONArray lines = new JSONArray();
    private String title;
    private int planned, cursor, start, depth;
    private boolean inString, escaped, done;

    StoryLineStream(Prefix callback) { this.callback = callback; }

    @Override public void append(String delta) throws Exception {
        if (done) return;
        text.append(delta);
        if (title == null) {
            var header = LINES.matcher(text);
            if (!header.find()) return;
            try {
                String prefix = text.substring(0, header.start()).trim();
                if (prefix.startsWith("```") && prefix.indexOf('\n') >= 0)
                    prefix = prefix.substring(prefix.indexOf('\n') + 1);
                var metadata = new JSONObject(prefix + "\"lines\":[]}");
                title = metadata.getString("title");
                planned = metadata.optInt("lineCount");
                cursor = header.end();
            } catch (JSONException error) {
                done = true;
                return;
            }
        }
        int before = lines.length();
        for (; cursor < text.length() && !done; cursor++) {
            char token = text.charAt(cursor);
            if (inString) {
                if (escaped) escaped = false;
                else if (token == '\\') escaped = true;
                else if (token == '"') inString = false;
            } else if (depth == 0) {
                if (token == '{') {
                    start = cursor;
                    depth = 1;
                } else if (token != ',' && !Character.isWhitespace(token)) {
                    done = true;
                }
            } else if (token == '"') {
                inString = true;
            } else if (token == '{') {
                depth++;
            } else if (token == '}' && --depth == 0) {
                try { lines.put(new JSONObject(text.substring(start, cursor + 1))); }
                catch (JSONException error) { done = true; }
            }
        }
        if (lines.length() > before)
            callback.accept(new JSONObject().put("title", title).put("lines", lines), planned);
    }
}
