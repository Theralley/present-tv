package local.present;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * A small HTTP server for the upload page and its API. Every API call needs the session
 * cookie that the PIN shown on the TV unlocks; POSTs also need an "X-Present: 1" header,
 * which a form on another website cannot send.
 */
final class WebServer {
    private static final String TAG = App.TAG;
    private static final String JSON = "application/json; charset=utf-8";
    private static final Set<String> KEYS = new HashSet<>(Arrays.asList(
            "next", "prev", "up", "down", "first", "last", "reload", "exit"));

    private static final long HEADER_DEADLINE_MS = 10_000;

    private final App app;
    // Six workers and a short queue: a flood of idle connections is turned away, not stored up.
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(6, 6, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(12));
    private byte[] page;
    private int failures;
    private long lockedUntil;

    WebServer(App app) {
        this.app = app;
    }

    void start() {
        Thread t = new Thread(this::run, "present-http");
        t.setDaemon(true);
        t.start();
    }

    private void run() {
        ServerSocket server = null;
        for (int port = 8080; port < 8090 && server == null; port++) {
            ServerSocket s = null;
            try {
                s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress(port));
                server = s;
            } catch (IOException e) {
                Log.w(TAG, "port " + port + " is taken");
                try {
                    if (s != null) s.close();
                } catch (IOException ignored) {
                    // Nothing to do.
                }
            }
        }
        if (server == null) return;
        app.serverStarted(server.getLocalPort());
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                try {
                    long accepted = System.currentTimeMillis();
                    pool.execute(() -> handle(s, accepted + HEADER_DEADLINE_MS));
                } catch (RejectedExecutionException busy) {
                    s.close();
                }
            } catch (IOException e) {
                Log.w(TAG, "accept failed", e);
            }
        }
    }

    /** Socket input whose read timeout shrinks to the time left before the header deadline. */
    private static final class DeadlineStream extends FilterInputStream {
        private final Socket socket;
        private final long deadline;
        private boolean inHeaders = true;

        DeadlineStream(Socket socket, long deadline) throws IOException {
            super(socket.getInputStream());
            this.socket = socket;
            this.deadline = deadline;
        }

        /** From here on, the body: an upload may pause, but not for more than 30 seconds. */
        void headersDone() throws IOException {
            inHeaders = false;
            socket.setSoTimeout(30_000);
        }

        private void arm() throws IOException {
            if (!inHeaders) return;
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) throw new SocketTimeoutException("headers too slow");
            socket.setSoTimeout((int) left);
        }

        @Override
        public int read() throws IOException {
            arm();
            return super.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            arm();
            return super.read(b, off, len);
        }
    }

    private static final class Request {
        final String method;
        final String path;
        final Map<String, String> query = new HashMap<>();
        final Map<String, String> headers;
        final InputStream in;
        final long length;

        Request(String method, String target, Map<String, String> headers, InputStream in) {
            this.method = method;
            this.headers = headers;
            this.in = in;
            int q = target.indexOf('?');
            this.path = q < 0 ? target : target.substring(0, q);
            if (q >= 0) {
                for (String pair : target.substring(q + 1).split("&")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) query.put(decode(pair.substring(0, eq)), decode(pair.substring(eq + 1)));
                }
            }
            long len = -1;
            try {
                String cl = headers.get("content-length");
                if (cl != null) len = Long.parseLong(cl.trim());
            } catch (NumberFormatException ignored) {
                // Treated as missing.
            }
            this.length = len;
        }
    }

    /**
     * The headers must arrive within ten seconds of the connection being accepted, time spent
     * waiting in the queue included, so idle connections clear out on their own.
     */
    private void handle(Socket socket, long deadline) {
        try (Socket s = socket) {
            DeadlineStream raw = new DeadlineStream(s, deadline);
            InputStream in = new BufferedInputStream(raw);
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            String first = readLine(in, deadline);
            if (first == null) return;
            String[] parts = first.split(" ");
            if (parts.length < 3) return;
            Map<String, String> headers = new HashMap<>();
            for (int i = 0; i < 100; i++) {
                String line = readLine(in, deadline);
                if (line == null || line.isEmpty()) break;
                int c = line.indexOf(':');
                if (c > 0) headers.put(line.substring(0, c).trim().toLowerCase(Locale.ROOT), line.substring(c + 1).trim());
            }
            raw.headersDone();
            route(new Request(parts[0], parts[1], headers, in), out);
            out.flush();
        } catch (IOException e) {
            // The browser went away; nothing to answer.
        }
    }

    private void route(Request r, OutputStream out) throws IOException {
        boolean get = r.method.equals("GET");
        boolean post = r.method.equals("POST");

        if (!localHost(r.headers.get("host"))) {
            error(out, 403, "Open the TV by its IP address");
            return;
        }
        if (get && (r.path.equals("/") || r.path.equals("/index.html"))) {
            send(out, 200, "text/html; charset=utf-8", page());
            return;
        }
        if (!r.path.startsWith("/api/")) {
            error(out, 404, "Not found");
            return;
        }
        if (post && !"1".equals(r.headers.get("x-present"))) {
            error(out, 403, "Missing X-Present header");
            return;
        }
        if (post && r.path.equals("/api/login")) {
            login(r, out);
            return;
        }
        if (!authorized(r)) {
            error(out, 401, "Enter the PIN shown on the TV");
            return;
        }
        if (get && r.path.equals("/api/list")) {
            list(out);
            return;
        }
        if (!post) {
            error(out, 405, "Use POST");
            return;
        }
        if (r.path.equals("/api/upload")) {
            upload(r, out);
            return;
        }
        drain(r);
        String id = r.query.get("id");
        switch (r.path) {
            case "/api/open":
                if (app.decks.get(id) == null) error(out, 404, "That presentation is not on the TV");
                else if (!app.open(id)) error(out, 409, "Open the Present app on the TV first");
                else ok(out);
                return;
            case "/api/delete":
                if (!app.decks.delete(id)) {
                    error(out, 404, "That presentation is not on the TV");
                } else {
                    app.deleted(id);
                    ok(out);
                }
                return;
            case "/api/key":
                String k = r.query.get("k");
                if (k == null || !KEYS.contains(k)) error(out, 400, "Unknown key");
                else if (!app.command(k)) error(out, 409, "Nothing is showing on the TV. Pick a presentation first.");
                else ok(out);
                return;
            default:
                error(out, 404, "Not found");
        }
    }

    /**
     * Guards against DNS rebinding: a website that points its own name at the TV's IP would be
     * same-origin with this server and could try PINs. Browsers here always use the IP address
     * (or a local name), so anything else is refused.
     */
    static boolean localHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        int colon = h.lastIndexOf(':');
        if (colon > 0 && h.indexOf(']') < colon) h = h.substring(0, colon);
        if (h.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return true;
        if (h.startsWith("[") && h.endsWith("]")) return true; // IPv6 literal
        if (h.equals("localhost") || !h.contains(".")) return true;
        return h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home")
                || h.endsWith(".internal") || h.endsWith(".home.arpa");
    }

    private void login(Request r, OutputStream out) throws IOException {
        String pin = new String(readBody(r, 64), StandardCharsets.UTF_8).trim();
        int status = checkPin(pin);
        if (status == 200) {
            send(out, 200, JSON, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8),
                    "Set-Cookie: present=" + app.token + "; Path=/; Max-Age=31536000; HttpOnly; SameSite=Strict");
        } else if (status == 429) {
            error(out, 429, "Too many wrong PINs. Wait a minute and try again.");
        } else {
            error(out, 403, "Wrong PIN");
        }
    }

    /** Five wrong PINs in a row lock the login for a minute. */
    private synchronized int checkPin(String pin) {
        long now = System.currentTimeMillis();
        if (now < lockedUntil) return 429;
        if (MessageDigest.isEqual(pin.getBytes(StandardCharsets.UTF_8), app.pin.getBytes(StandardCharsets.UTF_8))) {
            failures = 0;
            return 200;
        }
        failures++;
        if (failures % 5 == 0) lockedUntil = now + 60_000;
        return 403;
    }

    private boolean authorized(Request r) {
        String cookie = r.headers.get("cookie");
        if (cookie == null) return false;
        byte[] token = app.token.getBytes(StandardCharsets.UTF_8);
        for (String part : cookie.split(";")) {
            String p = part.trim();
            if (p.startsWith("present=") && MessageDigest.isEqual(p.substring(8).getBytes(StandardCharsets.UTF_8), token)) {
                return true;
            }
        }
        return false;
    }

    private void list(OutputStream out) throws IOException {
        List<Decks.Deck> decks = app.decks.list();
        StringBuilder b = new StringBuilder("{\"decks\":[");
        for (int i = 0; i < decks.size(); i++) {
            Decks.Deck d = decks.get(i);
            if (i > 0) b.append(',');
            b.append("{\"id\":").append(quote(d.id))
                    .append(",\"name\":").append(quote(d.name))
                    .append(",\"size\":").append(d.size)
                    .append(",\"modified\":").append(d.modified)
                    .append('}');
        }
        String playing = app.playing();
        b.append("],\"playing\":").append(playing == null ? "null" : quote(playing))
                .append(",\"onScreen\":").append(app.onScreen())
                .append('}');
        send(out, 200, JSON, b.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void upload(Request r, OutputStream out) throws IOException {
        String name = r.query.get("name");
        if (name != null) name = new File(name).getName().trim();
        if (name == null || name.isEmpty()) {
            error(out, 400, "Missing file name");
            return;
        }
        if (r.length < 0) {
            error(out, 411, "Send the file with a Content-Length header");
            return;
        }
        if (r.length > Decks.MAX_UPLOAD) {
            error(out, 413, "The file is larger than 200 MB");
            return;
        }
        if ("100-continue".equalsIgnoreCase(r.headers.get("expect"))) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        }
        File tmp = File.createTempFile("upload-", ".part", app.getCacheDir());
        try {
            try (OutputStream f = new FileOutputStream(tmp)) {
                copyExactly(r.in, f, r.length);
            }
            Decks.Deck d = app.decks.install(name, tmp);
            app.uploaded(d.id);
            send(out, 200, JSON, ("{\"ok\":true,\"id\":" + quote(d.id) + ",\"name\":" + quote(d.name) + "}")
                    .getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "upload failed", e);
            error(out, 400, e.getMessage() == null ? "Upload failed" : e.getMessage());
        } finally {
            tmp.delete();
        }
    }

    private byte[] page() throws IOException {
        if (page == null) {
            try (InputStream in = app.getAssets().open("web/index.html")) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                page = b.toByteArray();
            }
        }
        return page;
    }

    private static void ok(OutputStream out) throws IOException {
        send(out, 200, JSON, "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));
    }

    private static void error(OutputStream out, int code, String message) throws IOException {
        send(out, code, JSON, ("{\"error\":" + quote(message) + "}").getBytes(StandardCharsets.UTF_8));
    }

    private static void send(OutputStream out, int code, String type, byte[] body, String... extra) throws IOException {
        StringBuilder h = new StringBuilder("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n")
                .append("Content-Type: ").append(type).append("\r\n")
                .append("Content-Length: ").append(body.length).append("\r\n")
                .append("Cache-Control: no-store\r\n")
                .append("X-Content-Type-Options: nosniff\r\n")
                .append("Connection: close\r\n");
        for (String e : extra) h.append(e).append("\r\n");
        h.append("\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        out.write(body);
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 403: return "Forbidden";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 409: return "Conflict";
            case 411: return "Length Required";
            case 413: return "Payload Too Large";
            case 429: return "Too Many Requests";
            default: return "Error";
        }
    }

    private static byte[] readBody(Request r, int max) throws IOException {
        if (r.length <= 0) return new byte[0];
        if (r.length > max) throw new IOException("body too large");
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        copyExactly(r.in, b, r.length);
        return b.toByteArray();
    }

    /** Reads and drops a small request body so the browser sees a clean answer. */
    private static void drain(Request r) throws IOException {
        if (r.length > 0 && r.length <= 64 * 1024) copyExactly(r.in, new ByteArrayOutputStream(), r.length);
    }

    private static void copyExactly(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = length;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new IOException("The upload was cut off");
            out.write(buf, 0, n);
            left -= n;
        }
    }

    /** One header line. The request line and headers together must arrive before the deadline. */
    private static String readLine(InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 8192) throw new IOException("header line too long");
            if (System.currentTimeMillis() > deadline) throw new IOException("headers too slow");
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20 || c == '<' || c == '>' || c == '&') b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.append('"').toString();
    }
}
