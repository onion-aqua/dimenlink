package com.campusshowcase.host;

import java.io.BufferedReader;

final class SseEvents {
    interface Listener {
        boolean accept(long cursor, String type, String data) throws Exception;
    }

    static void read(BufferedReader reader, long cursor, Listener listener) throws Exception {
        String line, type = "message";
        long id = -1;
        StringBuilder data = new StringBuilder();
        while ((line = reader.readLine()) != null) {
            if (line.isEmpty()) {
                if (id > cursor && data.length() > 0) {
                    cursor = id;
                    if (!listener.accept(id, type, data.substring(0, data.length() - 1))) return;
                }
                type = "message";
                id = -1;
                data.setLength(0);
            } else if (line.startsWith("event:")) type = line.substring(6).trim();
            else if (line.startsWith("id:")) id = Long.parseLong(line.substring(3).trim());
            else if (line.startsWith("data:")) {
                int start = line.startsWith("data: ") ? 6 : 5;
                data.append(line.substring(start)).append('\n');
            }
        }
    }
}
