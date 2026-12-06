package com.local.karaoke.http;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 流式 multipart/form-data 解析器（无 Android 依赖，可单测）。
 * 仅解析文件字段，逐个交给 Sink 写入，避免大文件占用内存。
 */
public final class MultipartParser {

    public interface Sink {
        OutputStream open(String safeName) throws IOException;
    }

    private MultipartParser() {
    }

    /**
     * @return 成功保存的文件数量
     */
    public static int parse(InputStream rawIn, long contentLength, String boundary,
                            Sink sink) throws IOException {
        InputStream in = new BufferedInputStream(
                new LimitedInputStream(rawIn, contentLength), 64 * 1024);
        String opening = readAsciiLine(in);
        if (opening == null || !opening.trim().equals("--" + boundary)) return 0;

        int saved = 0;
        while (true) {
            String filename = null;
            String line;
            while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.startsWith("content-disposition:")) {
                    filename = utf8(param(line, "filename"));
                    String extended = extendedFilename(line);
                    if (extended != null) filename = extended;
                }
            }
            if (line == null) break;

            String safe = filename == null ? "" : sanitize(filename);
            boolean ended;
            if (safe.isEmpty()) {
                ended = copyUntilBoundary(in, null, boundary);
            } else {
                OutputStream fileOut = null;
                try {
                    fileOut = sink.open(safe);
                    ended = copyUntilBoundary(in, fileOut, boundary);
                    fileOut.flush();
                } catch (IOException e) {
                    ended = copyUntilBoundary(in, null, boundary);
                } finally {
                    if (fileOut != null) {
                        try {
                            fileOut.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
                if (ended) saved++;
            }
            if (!ended) break;

            int a = in.read();
            if (a == -1) break;
            if (a == '-') {
                int b = in.read();
                if (b == '-' || b == -1) break;
                readAsciiLine(in);
            } else if (a == '\r') {
                in.read();
            } else {
                readAsciiLine(in);
            }
        }
        return saved;
    }

    static boolean copyUntilBoundary(InputStream in, OutputStream rawOut, String boundary)
            throws IOException {
        byte[] delim = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        OutputStream out = rawOut == null ? null
                : new java.io.BufferedOutputStream(rawOut, 64 * 1024);
        int state = 0;
        int b;
        boolean found = false;
        // 外层已是 BufferedInputStream，逐字节读取不会丢边界后的数据
        while ((b = in.read()) != -1) {
            if (b == (delim[state] & 0xFF)) {
                state++;
                if (state == delim.length) {
                    found = true;
                    break;
                }
            } else {
                if (state > 0) {
                    if (out != null) out.write(delim, 0, state);
                    state = 0;
                    if (b == (delim[0] & 0xFF)) {
                        state = 1;
                    } else if (out != null) {
                        out.write(b);
                    }
                } else if (out != null) {
                    out.write(b);
                }
            }
        }
        if (!found && state > 0 && out != null) out.write(delim, 0, state);
        if (out != null) out.flush();
        return found;
    }

    static String readAsciiLine(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') out.write(b);
        }
        if (b == -1 && out.size() == 0) return null;
        return new String(out.toByteArray(), StandardCharsets.ISO_8859_1);
    }

    static String param(String header, String key) {
        String lower = header.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf(key + "=");
        if (idx < 0) return null;
        if (idx > 0 && header.charAt(idx - 1) == '*') return null;
        int i = idx + key.length() + 1;
        if (i >= header.length()) return null;
        char c = header.charAt(i);
        if (c == '"') {
            int end = header.indexOf('"', i + 1);
            if (end < 0) return null;
            return header.substring(i + 1, end);
        }
        int end = header.indexOf(';', i);
        if (end < 0) end = header.length();
        return header.substring(i, end).trim();
    }

    static String extendedFilename(String header) {
        int idx = header.toLowerCase(Locale.ROOT).indexOf("filename*=");
        if (idx < 0) return null;
        String rest = header.substring(idx + "filename*=".length()).trim();
        int end = rest.indexOf(';');
        if (end >= 0) rest = rest.substring(0, end);
        rest = rest.trim();
        if (rest.length() < 3) return null;
        int p1 = rest.indexOf('\'');
        int p2 = p1 < 0 ? -1 : rest.indexOf('\'', p1 + 1);
        if (p2 < 0) return null;
        String encoded = rest.substring(p2 + 1);
        try {
            return URLDecoder.decode(encoded, "UTF-8");
        } catch (Throwable t) {
            return encoded;
        }
    }

    static String utf8(String s) {
        if (s == null) return null;
        try {
            return new String(s.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return s;
        }
    }

    static String sanitize(String name) {
        String n = name.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.replaceAll("[\\x00-\\x1F]", "").trim();
        if (n.isEmpty() || ".".equals(n) || "..".equals(n)) return "";
        return n;
    }

    static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;

        LimitedInputStream(InputStream in, long limit) {
            this.in = in;
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b >= 0) remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int toRead = (int) Math.min(len, remaining);
            int n = in.read(b, off, toRead);
            if (n > 0) remaining -= n;
            return n;
        }
    }
}
