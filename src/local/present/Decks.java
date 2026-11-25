package local.present;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * The presentations stored on the TV. Each deck is a folder under files/decks/&lt;id&gt;
 * holding the deck's files plus two small metadata files: ".name" (the name to show)
 * and ".entry" (the page to open, relative to the folder).
 */
final class Decks {
    static final long MAX_UPLOAD = 200L * 1024 * 1024;
    private static final long MAX_UNZIPPED = 500L * 1024 * 1024;
    private static final int MAX_ENTRIES = 5000;

    static final class Deck {
        final String id;
        final String name;
        final String entry;
        final long size;
        final long modified;

        Deck(String id, String name, String entry, long size, long modified) {
            this.id = id;
            this.name = name;
            this.entry = entry;
            this.size = size;
            this.modified = modified;
        }
    }

    private final File root;

    Decks(File filesDir) {
        root = new File(filesDir, "decks");
        root.mkdirs();
        File[] leftovers = root.listFiles((dir, name) -> name.startsWith(".staging-") || name.startsWith(".old-"));
        if (leftovers != null) {
            for (File f : leftovers) deleteTree(f);
        }
    }

    synchronized List<Deck> list() {
        List<Deck> out = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs != null) {
            for (File dir : dirs) {
                Deck deck = read(dir);
                if (deck != null) out.add(deck);
            }
        }
        Collections.sort(out, (a, b) -> Long.compare(b.modified, a.modified));
        return out;
    }

    synchronized Deck get(String id) {
        return validId(id) ? read(new File(root, id)) : null;
    }

    synchronized boolean delete(String id) {
        if (!validId(id)) return false;
        File dir = new File(root, id);
        if (!dir.isDirectory()) return false;
        deleteTree(dir);
        return true;
    }

    /**
     * Stores an uploaded .html, .htm or .zip file as a deck. A deck with the same name is
     * replaced, so uploading a new version of a file updates it in place. The unpacking runs
     * outside the lock (each upload has its own staging folder, which list() skips), so a big
     * zip never makes the TV's list screen wait.
     */
    Deck install(String fileName, File upload) throws IOException {
        String lower = fileName.toLowerCase(Locale.ROOT);
        String base = fileName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);

        File staging = new File(root, ".staging-" + System.nanoTime());
        if (!staging.mkdirs()) throw new IOException("Could not write to the TV's storage");
        try {
            String entry;
            if (lower.endsWith(".zip")) {
                unzip(upload, staging);
                entry = findEntry(staging);
                if (entry == null) throw new IOException("The zip has no .html file in it");
            } else if (lower.endsWith(".html") || lower.endsWith(".htm")) {
                copy(upload, new File(staging, "index.html"));
                entry = "index.html";
            } else {
                throw new IOException("Only .html, .htm and .zip files can be shown");
            }
            writeText(new File(staging, ".name"), base);
            // Written last: its modification time is the deck's date.
            writeText(new File(staging, ".entry"), entry);

            return swapIn(staging, base, slug(base));
        } finally {
            if (staging.exists()) deleteTree(staging);
        }
    }

    /**
     * Moves an unpacked upload into place. The same name replaces its old version; a different
     * name that happens to give the same id ("Q&A" and "Q-A") gets "-2", "-3" and so on.
     */
    private synchronized Deck swapIn(File staging, String name, String slug) throws IOException {
        String id = slug;
        for (int n = 2; ; n++) {
            Deck existing = read(new File(root, id));
            if (existing == null || existing.name.equals(name)) break;
            String suffix = "-" + n;
            id = slug.substring(0, Math.min(slug.length(), 60 - suffix.length())) + suffix;
        }
        File target = new File(root, id);
        File old = new File(root, ".old-" + System.nanoTime());
        if (target.exists() && !target.renameTo(old)) throw new IOException("Could not replace the old version");
        if (!staging.renameTo(target)) {
            old.renameTo(target);
            throw new IOException("Could not save the presentation");
        }
        deleteTree(old);
        return read(target);
    }

    /** The file a deck page asked for, or null when it does not exist or lies outside the deck. */
    File resolve(String id, String path) {
        if (!validId(id)) return null;
        File dir = new File(root, id);
        try {
            File f = new File(dir, path == null ? "" : path);
            String dirPath = dir.getCanonicalPath();
            String canonical = f.getCanonicalPath();
            if (!canonical.equals(dirPath) && !canonical.startsWith(dirPath + File.separator)) return null;
            if (f.isDirectory()) f = new File(f, "index.html");
            return f.isFile() ? f : null;
        } catch (IOException e) {
            return null;
        }
    }

    static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9]([a-z0-9-]{0,58}[a-z0-9])?");
    }

    /** A folder and host-name safe id: lower-case letters, digits and dashes. */
    static String slug(String name) {
        StringBuilder b = new StringBuilder();
        for (char c : name.toLowerCase(Locale.ROOT).toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) b.append(c);
            else if (c == 'å' || c == 'ä' || c == 'á' || c == 'à') b.append('a');
            else if (c == 'ö' || c == 'ø' || c == 'ó') b.append('o');
            else if (c == 'é' || c == 'è') b.append('e');
            else if (c == 'ü') b.append('u');
            else if (b.length() > 0 && b.charAt(b.length() - 1) != '-') b.append('-');
            if (b.length() >= 60) break;
        }
        while (b.length() > 0 && b.charAt(b.length() - 1) == '-') b.setLength(b.length() - 1);
        return b.length() == 0 ? "deck" : b.toString();
    }

    static String mime(String fileName) {
        String n = fileName.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot < 0 ? "" : n.substring(dot + 1);
        switch (ext) {
            case "html": case "htm": return "text/html";
            case "css": return "text/css";
            case "js": case "mjs": return "text/javascript";
            case "json": case "map": return "application/json";
            case "md": case "markdown": return "text/markdown";
            case "txt": return "text/plain";
            case "xml": return "application/xml";
            case "svg": return "image/svg+xml";
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "avif": return "image/avif";
            case "ico": return "image/x-icon";
            case "woff": return "font/woff";
            case "woff2": return "font/woff2";
            case "ttf": return "font/ttf";
            case "otf": return "font/otf";
            case "mp4": case "m4v": return "video/mp4";
            case "webm": return "video/webm";
            case "mp3": return "audio/mpeg";
            case "m4a": return "audio/mp4";
            case "wav": return "audio/wav";
            case "ogg": return "audio/ogg";
            case "pdf": return "application/pdf";
            case "wasm": return "application/wasm";
            default: return "application/octet-stream";
        }
    }

    private static Deck read(File dir) {
        if (!dir.isDirectory() || !validId(dir.getName())) return null;
        File entryFile = new File(dir, ".entry");
        String entry = readText(entryFile);
        if (entry == null || entry.isEmpty()) return null;
        String name = readText(new File(dir, ".name"));
        if (name == null || name.isEmpty()) name = dir.getName();
        return new Deck(dir.getName(), name, entry, treeSize(dir), entryFile.lastModified());
    }

    /** The shallowest index.html, or else the shallowest .html file, in the unpacked zip. */
    private static String findEntry(File top) {
        ArrayDeque<File> queue = new ArrayDeque<>();
        queue.add(top);
        while (!queue.isEmpty()) {
            File dir = queue.poll();
            File[] kids = dir.listFiles();
            if (kids == null) continue;
            Arrays.sort(kids);
            File index = new File(dir, "index.html");
            if (index.isFile()) return relative(top, index);
            for (File k : kids) {
                String n = k.getName().toLowerCase(Locale.ROOT);
                if (k.isFile() && !n.startsWith(".") && (n.endsWith(".html") || n.endsWith(".htm"))) return relative(top, k);
            }
            for (File k : kids) {
                if (k.isDirectory() && !k.getName().startsWith(".") && !k.getName().equals("__MACOSX")) queue.add(k);
            }
        }
        return null;
    }

    private static String relative(File top, File f) {
        return top.toURI().relativize(f.toURI()).getPath();
    }

    private static void unzip(File zip, File dest) throws IOException {
        String destPath = dest.getCanonicalPath() + File.separator;
        long total = 0;
        int entries = 0;
        byte[] buf = new byte[64 * 1024];
        try (ZipInputStream in = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (++entries > MAX_ENTRIES) throw new IOException("The zip has more than " + MAX_ENTRIES + " files");
                String name = e.getName();
                if (name.startsWith("__MACOSX/") || name.endsWith(".DS_Store")) {
                    // Read past it, but count it: getNextEntry() would unpack it anyway.
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_UNZIPPED) throw new IOException("The zip unpacks to more than 500 MB");
                    }
                    continue;
                }
                if (name.split("/").length > 32) throw new IOException("The zip's folders are nested too deep");
                File out = new File(dest, name);
                if (!out.getCanonicalPath().startsWith(destPath)) throw new IOException("The zip has an unsafe path: " + name);
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                File parent = out.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_UNZIPPED) throw new IOException("The zip unpacks to more than 500 MB");
                        os.write(buf, 0, n);
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            throw new IOException("The zip could not be read: " + e.getMessage());
        }
    }

    private static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    private static String readText(File f) {
        if (!f.isFile()) return null;
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeText(File f, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static long treeSize(File f) {
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += treeSize(k);
        return total;
    }

    static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
