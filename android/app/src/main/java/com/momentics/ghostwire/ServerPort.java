package com.momentics.ghostwire;

/** Меняет только server.port, не трогая остальные числа в конфиге. */
final class ServerPort {
    private ServerPort() {
    }

    static String rewrite(String json, int port) {
        if (json == null || port < 1 || port > 65535) {
            throw new IllegalArgumentException("port");
        }
        int body = serverObject(json);
        int value = portValue(json, body);
        int end = value;
        while (end < json.length() && json.charAt(end) >= '0' && json.charAt(end) <= '9') {
            end++;
        }
        if (end == value) {
            throw new IllegalArgumentException("port");
        }
        return json.substring(0, value) + port + json.substring(end);
    }

    private static int serverObject(String json) {
        int depth = 0;
        for (int i = 0; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') {
                int start = i + 1;
                i = endString(json, start);
                int colon = skipSpace(json, i + 1);
                if (colon < json.length() && json.charAt(colon) == ':' && depth == 1
                        && "server".equals(json.substring(start, i))) {
                    int value = skipSpace(json, colon + 1);
                    if (value < json.length() && json.charAt(value) == '{') {
                        return value;
                    }
                    throw new IllegalArgumentException("port");
                }
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        throw new IllegalArgumentException("port");
    }

    private static int portValue(String json, int objectStart) {
        int depth = 0;
        for (int i = objectStart; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') {
                int start = i + 1;
                i = endString(json, start);
                int colon = skipSpace(json, i + 1);
                if (colon < json.length() && json.charAt(colon) == ':' && depth == 1
                        && "port".equals(json.substring(start, i))) {
                    int value = skipSpace(json, colon + 1);
                    if (value >= json.length() || json.charAt(value) < '0' || json.charAt(value) > '9') {
                        throw new IllegalArgumentException("port");
                    }
                    return value;
                }
                continue;
            }
            if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                if (depth == 1 && c == '}') {
                    break;
                }
                depth--;
            }
        }
        throw new IllegalArgumentException("port");
    }

    private static int endString(String json, int start) {
        boolean escape = false;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escape) {
                escape = false;
            } else if (c == '\\') {
                escape = true;
            } else if (c == '"') {
                return i;
            }
        }
        throw new IllegalArgumentException("port");
    }

    private static int skipSpace(String json, int index) {
        while (index < json.length()) {
            char c = json.charAt(index);
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
                return index;
            }
            index++;
        }
        return index;
    }
}
