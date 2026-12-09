package com.momentics.ghostwire;

/**
 * Перед запуском движка в конфиге должен быть один объект server
 * с одним loopback-адресом. Повтор ключа, второй JSON-документ,
 * экранирование и чужая запись bind_address отклоняются.
 */
public final class ConfigGuard {
    static final String REJECTED = "config rejected";
    static final String NOT_LOOPBACK = "bind address is not loopback";
    private static final int MAX_CHARS = 1_000_000;
    private static final int MAX_DEPTH = 40;

    private ConfigGuard() {
    }

    public static final class Listen {
        public final String host;
        public final int port;

        Listen(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    public static Listen requireLoopback(String json) {
        if (json == null || json.length() > MAX_CHARS) {
            throw rejected();
        }
        Parser parser = new Parser(json);
        Listen listen = parser.parse();
        if (!LoopbackPolicy.isAllowed(listen.host, listen.port)) {
            throw new IllegalArgumentException(NOT_LOOPBACK);
        }
        return listen;
    }

    private static IllegalArgumentException rejected() {
        return new IllegalArgumentException(REJECTED);
    }

    private static final class Parser {
        private final String text;
        private int index;
        private int depth;
        private boolean sawServer;
        private boolean bindInServer;
        private String host;
        private int port = Integer.MIN_VALUE;

        Parser(String text) {
            this.text = text;
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                index = 1;
            }
        }

        Listen parse() {
            skipWs();
            if (index >= text.length() || text.charAt(index) != '{') {
                throw rejected();
            }
            parseObject(true, false);
            skipWs();
            if (index != text.length() || !sawServer || !bindInServer || host == null) {
                throw rejected();
            }
            if (port == Integer.MIN_VALUE) {
                throw rejected();
            }
            return new Listen(host, port);
        }

        private void parseObject(boolean root, boolean inServer) {
            if (depth >= MAX_DEPTH) {
                throw rejected();
            }
            depth++;
            try {
                expect('{');
                skipWs();
                if (index < text.length() && text.charAt(index) == '}') {
                    index++;
                    return;
                }
                while (true) {
                    String key = parseString();
                    skipWs();
                    expect(':');
                    if (root && "server".equals(key)) {
                        if (sawServer) {
                            throw rejected();
                        }
                        sawServer = true;
                        skipWs();
                        if (index >= text.length() || text.charAt(index) != '{') {
                            throw rejected();
                        }
                        parseObject(false, true);
                    } else if ("bind_address".equals(key)) {
                        if (host != null) {
                            throw rejected();
                        }
                        host = parseString();
                        bindInServer = inServer;
                    } else if (inServer && "port".equals(key)) {
                        if (port != Integer.MIN_VALUE) {
                            throw rejected();
                        }
                        port = parsePort();
                    } else {
                        parseValue();
                    }
                    skipWs();
                    if (index >= text.length()) {
                        throw rejected();
                    }
                    char mark = text.charAt(index);
                    if (mark == ',') {
                        index++;
                        skipWs();
                        continue;
                    }
                    if (mark == '}') {
                        index++;
                        return;
                    }
                    throw rejected();
                }
            } finally {
                depth--;
            }
        }

        private void parseArray() {
            if (depth >= MAX_DEPTH) {
                throw rejected();
            }
            depth++;
            try {
                expect('[');
                skipWs();
                if (index < text.length() && text.charAt(index) == ']') {
                    index++;
                    return;
                }
                while (true) {
                    parseValue();
                    skipWs();
                    if (index >= text.length()) {
                        throw rejected();
                    }
                    char mark = text.charAt(index);
                    if (mark == ',') {
                        index++;
                        continue;
                    }
                    if (mark == ']') {
                        index++;
                        return;
                    }
                    throw rejected();
                }
            } finally {
                depth--;
            }
        }

        private void parseValue() {
            skipWs();
            if (index >= text.length()) {
                throw rejected();
            }
            char mark = text.charAt(index);
            if (mark == '{') {
                parseObject(false, false);
            } else if (mark == '[') {
                parseArray();
            } else if (mark == '"') {
                parseString();
            } else if (mark == 't') {
                expectLiteral("true");
            } else if (mark == 'f') {
                expectLiteral("false");
            } else if (mark == 'n') {
                expectLiteral("null");
            } else if (mark == '-' || isDigit(mark)) {
                skipNumber();
            } else {
                throw rejected();
            }
        }

        private int parsePort() {
            skipWs();
            if (index >= text.length() || !isDigit(text.charAt(index))) {
                throw rejected();
            }
            if (text.charAt(index) == '0') {
                index++;
                if (index < text.length() && (isDigit(text.charAt(index)) || isNumberTail(text.charAt(index)))) {
                    throw rejected();
                }
                return 0;
            }
            int value = 0;
            while (index < text.length() && isDigit(text.charAt(index))) {
                int digit = text.charAt(index) - '0';
                if (value > (Integer.MAX_VALUE - digit) / 10) {
                    throw rejected();
                }
                value = value * 10 + digit;
                index++;
            }
            if (index < text.length() && isNumberTail(text.charAt(index))) {
                throw rejected();
            }
            return value;
        }

        private void skipNumber() {
            if (index < text.length() && text.charAt(index) == '-') {
                index++;
            }
            if (index >= text.length() || !isDigit(text.charAt(index))) {
                throw rejected();
            }
            if (text.charAt(index) == '0') {
                index++;
                if (index < text.length() && isDigit(text.charAt(index))) {
                    throw rejected();
                }
            } else {
                while (index < text.length() && isDigit(text.charAt(index))) {
                    index++;
                }
            }
            if (index < text.length() && text.charAt(index) == '.') {
                index++;
                if (index >= text.length() || !isDigit(text.charAt(index))) {
                    throw rejected();
                }
                while (index < text.length() && isDigit(text.charAt(index))) {
                    index++;
                }
            }
            if (index < text.length() && (text.charAt(index) == 'e' || text.charAt(index) == 'E')) {
                index++;
                if (index < text.length() && (text.charAt(index) == '+' || text.charAt(index) == '-')) {
                    index++;
                }
                if (index >= text.length() || !isDigit(text.charAt(index))) {
                    throw rejected();
                }
                while (index < text.length() && isDigit(text.charAt(index))) {
                    index++;
                }
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder value = new StringBuilder();
            while (index < text.length()) {
                char mark = text.charAt(index++);
                if (mark == '"') {
                    return value.toString();
                }
                if (mark == '\\') {
                    if (index >= text.length()) {
                        throw rejected();
                    }
                    char escaped = text.charAt(index++);
                    switch (escaped) {
                        case '"':
                        case '\\':
                        case '/':
                            value.append(escaped);
                            break;
                        case 'b':
                            value.append('\b');
                            break;
                        case 'f':
                            value.append('\f');
                            break;
                        case 'n':
                            value.append('\n');
                            break;
                        case 'r':
                            value.append('\r');
                            break;
                        case 't':
                            value.append('\t');
                            break;
                        case 'u':
                            value.append(hex4());
                            break;
                        default:
                            throw rejected();
                    }
                    continue;
                }
                if (mark < 0x20) {
                    throw rejected();
                }
                value.append(mark);
            }
            throw rejected();
        }

        private char hex4() {
            if (index + 4 > text.length()) {
                throw rejected();
            }
            int code = 0;
            for (int n = 0; n < 4; n++) {
                char mark = text.charAt(index++);
                code <<= 4;
                if (mark >= '0' && mark <= '9') {
                    code += mark - '0';
                } else if (mark >= 'a' && mark <= 'f') {
                    code += mark - 'a' + 10;
                } else if (mark >= 'A' && mark <= 'F') {
                    code += mark - 'A' + 10;
                } else {
                    throw rejected();
                }
            }
            return (char) code;
        }

        private void expectLiteral(String literal) {
            for (int n = 0; n < literal.length(); n++) {
                if (index >= text.length() || text.charAt(index) != literal.charAt(n)) {
                    throw rejected();
                }
                index++;
            }
            if (index < text.length()) {
                char mark = text.charAt(index);
                if (isDigit(mark) || (mark >= 'a' && mark <= 'z') || (mark >= 'A' && mark <= 'Z') || mark == '_') {
                    throw rejected();
                }
            }
        }

        private void expect(char mark) {
            skipWs();
            if (index >= text.length() || text.charAt(index) != mark) {
                throw rejected();
            }
            index++;
        }

        private void skipWs() {
            while (index < text.length()) {
                char mark = text.charAt(index);
                if (mark != ' ' && mark != '\n' && mark != '\r' && mark != '\t') {
                    return;
                }
                index++;
            }
        }

        private static boolean isDigit(char mark) {
            return mark >= '0' && mark <= '9';
        }

        private static boolean isNumberTail(char mark) {
            return mark == '.' || mark == 'e' || mark == 'E';
        }
    }
}
