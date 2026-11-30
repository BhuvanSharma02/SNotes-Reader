package local.snotes.companion;

import android.content.SharedPreferences;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

final class Cloud implements SyncStore {
    private static final String BUCKET = "notes-reader";
    private static final int CHUNK = 16 * 1024 * 1024;
    private static final long DIRECT_LIMIT = 48L * 1024 * 1024;
    static final long LIMIT = 128L * 1024 * 1024;
    final SharedPreferences prefs;
    private final String origin, key;
    private String access, refresh, uid;
    private long expires;

    Cloud(SharedPreferences prefs) {
        this(prefs, prefs.getString("project", ""), prefs.getString("key", ""));
        access = prefs.getString("access", "");
        refresh = prefs.getString("refresh", "");
        uid = prefs.getString("user", "");
        expires = prefs.getLong("expires", 0);
    }

    Cloud(SharedPreferences prefs, String origin, String key) {
        this.prefs = prefs;
        this.origin = origin;
        this.key = key;
    }

    void signIn(String email, String password) throws Exception {
        authenticate("password", new JSONObject().put("email", email).put("password", password));
    }

    private void authenticate(String grant, JSONObject body) throws Exception {
        JSONObject session = new JSONObject(json("/auth/v1/token?grant_type=" + grant, body, false));
        String user = session.getJSONObject("user").getString("id");
        if (!user.matches("[0-9a-fA-F-]{36}")) throw new IOException("Invalid account identifier");
        if (uid != null && !uid.isEmpty() && !uid.equals(user)) throw new IOException("Sign in again");
        uid = user;
        access = session.getString("access_token");
        refresh = session.getString("refresh_token");
        expires = System.currentTimeMillis() + session.getLong("expires_in") * 1000;
        if (!prefs.edit().putString("project", origin).putString("key", key)
                .putString("user", uid).putString("access", access).putString("refresh", refresh)
                .putLong("expires", expires).commit()) throw new IOException("Could not save the cloud session");
    }

    @Override public String account() throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest((origin + "/" + uid).getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(hash, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private void ensureSession() throws Exception {
        if (access == null || access.isEmpty() || expires <= System.currentTimeMillis() + 60000) {
            if (refresh == null || refresh.isEmpty()) throw new IOException("Sign in to your cloud library");
            authenticate("refresh_token", new JSONObject().put("refresh_token", refresh));
        }
    }

    @Override public JSONArray list() throws Exception {
        ensureSession();
        JSONArray result = new JSONArray();
        for (int offset = 0; ; offset += 100) {
            JSONObject query = new JSONObject().put("prefix", uid + "/").put("limit", 100)
                    .put("offset", offset).put("sortBy", new JSONObject().put("column", "name").put("order", "asc"));
            JSONArray batch = new JSONArray(json("/storage/v1/object/list/" + BUCKET, query, true));
            for (int i = 0; i < batch.length(); i++) {
                JSONObject item = batch.getJSONObject(i);
                if (validKey(item.optString("name"))) result.put(item);
            }
            if (batch.length() < 100) return result;
        }
    }

    @Override public void upload(String name, File file, Progress progress) throws Exception {
        ensureSession();
        long size = file.length();
        if (size <= 0 || size > LIMIT) throw new IOException("Notes must be at most 128 MiB");
        try (InputStream input = new FileInputStream(file)) {
            if (size <= DIRECT_LIMIT) {
                put(name, "application/octet-stream", input, size);
                progress.transferred(size);
                return;
            }
            String digest = sha256(file);
            int parts = (int) ((size + CHUNK - 1) / CHUNK);
            for (int i = 0; i < parts; i++) {
                put(part(digest, i), "application/octet-stream", input, Math.min(CHUNK, size - (long) i * CHUNK));
                progress.transferred(Math.min(size, (long) (i + 1) * CHUNK));
            }
            byte[] manifest = new JSONObject().put("format", "notes-reader-parts-v1")
                    .put("sha256", digest).put("size", size).toString().getBytes(StandardCharsets.UTF_8);
            put(name, "application/json", new ByteArrayInputStream(manifest), manifest.length);
        }
    }

    private void put(String name, String type, InputStream input, long bytes) throws Exception {
        HttpURLConnection connection = objectConnection("", name);
        try {
            connection.setRequestMethod("POST");
            connection.setRequestProperty("x-upsert", "true");
            connection.setRequestProperty("Content-Type", type);
            connection.setRequestProperty("cache-control", "no-cache");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes);
            try (OutputStream output = connection.getOutputStream()) {
                byte[] buffer = new byte[65536];
                for (long remaining = bytes; remaining > 0;) {
                    int read = input.read(buffer, 0, (int) Math.min(remaining, buffer.length));
                    if (read == -1) throw new EOFException("The note changed during upload");
                    output.write(buffer, 0, read);
                    remaining -= read;
                }
            }
            check(connection);
        } finally { connection.disconnect(); }
    }

    @Override public void download(String name, File file) throws Exception {
        ensureSession();
        HttpURLConnection connection = objectConnection("authenticated/", name);
        JSONObject manifest;
        try {
            check(connection);
            try (BufferedInputStream input = new BufferedInputStream(connection.getInputStream())) {
                input.mark(1);
                int first = input.read();
                input.reset();
                if (first != '{') {
                    if (first != 'P' && first != '%') throw new IOException("Invalid Samsung Notes file");
                    try (OutputStream output = new FileOutputStream(file)) { copy(input, output, LIMIT); }
                    return;
                }
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                copy(input, body, 4096);
                manifest = new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally { connection.disconnect(); }
        long size = manifest.getLong("size");
        String digest = manifest.getString("sha256");
        if (!"notes-reader-parts-v1".equals(manifest.optString("format")) ||
                !digest.matches("[0-9a-f]{64}") || size <= CHUNK || size > LIMIT) {
            throw new IOException("Invalid note parts manifest");
        }
        try (OutputStream output = new FileOutputStream(file)) {
            for (int i = 0; (long) i * CHUNK < size; i++) {
                long expected = Math.min(CHUNK, size - (long) i * CHUNK);
                HttpURLConnection chunk = objectConnection("authenticated/", part(digest, i));
                try {
                    check(chunk);
                    try (InputStream input = chunk.getInputStream()) { copy(input, output, expected); }
                } finally { chunk.disconnect(); }
            }
        }
        if (file.length() != size || !digest.equals(sha256(file))) {
            throw new IOException("Note integrity check failed. Try syncing again.");
        }
    }

    private HttpURLConnection objectConnection(String mode, String name) throws IOException {
        return connection("/storage/v1/object/" + mode + BUCKET + "/" + uid + "/" + name, true);
    }

    private static String part(String digest, int index) { return "parts/" + digest + "/" + index; }

    private static String sha256(File file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int read; (read = input.read(buffer)) != -1;) hash.update(buffer, 0, read);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte value : hash.digest()) {
            hex.append(Character.forDigit((value >>> 4) & 15, 16));
            hex.append(Character.forDigit(value & 15, 16));
        }
        return hex.toString();
    }

    static boolean validKey(String key) {
        if (!key.matches("[A-Za-z0-9_-]{1,235}\\.sdocx")) return false;
        try {
            String path = notePath(key);
            int slash = path.indexOf('/');
            if (slash >= 0 && (!validFolder(path.substring(0, slash)) || slash != path.lastIndexOf('/'))) return false;
            String filename = path.substring(slash + 1);
            return supportedName(filename)
                    && filename.codePoints().noneMatch(c -> c == '\\' || Character.isISOControl(c))
                    && noteKey(path).equals(key);
        } catch (IllegalArgumentException ex) { return false; }
    }

    static boolean supportedName(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return (lower.endsWith(".pdf") && name.length() > 4) || (lower.endsWith(".sdocx") && name.length() > 6);
    }

    static String noteKey(String filename) {
        return Base64.encodeToString(filename.getBytes(StandardCharsets.UTF_8),
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP) + ".sdocx";
    }

    static String notePath(String key) {
        return new String(Base64.decode(key.substring(0, key.length() - 6),
                Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8);
    }

    static String noteKey(String folder, String filename) {
        return noteKey(folder.isEmpty() ? filename : folder + "/" + filename);
    }

    static String folderName(String key) {
        String path = notePath(key);
        int slash = path.indexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    static String filename(String key) {
        String path = notePath(key);
        return path.substring(path.lastIndexOf('/') + 1);
    }

    static boolean validFolder(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.getBytes(StandardCharsets.UTF_8).length <= 64
                && name.codePoints().noneMatch(c -> c == '/' || c == '\\' || Character.isISOControl(c));
    }

    static String title(String key) {
        return filename(key).replaceFirst("(?i)\\.(sdocx|pdf)$", "");
    }

    private String json(String path, JSONObject body, boolean signed) throws Exception {
        HttpURLConnection connection = connection(path, signed);
        try {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            check(connection);
            try (InputStream input = connection.getInputStream()) { return read(input); }
        } finally { connection.disconnect(); }
    }

    private HttpURLConnection connection(String path, boolean signed) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(origin + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("apikey", key);
        if (signed) connection.setRequestProperty("Authorization", "Bearer " + access);
        return connection;
    }

    private static void check(HttpURLConnection connection) throws Exception {
        int code = connection.getResponseCode();
        if (code >= 200 && code < 300) return;
        String message = "Cloud request failed (" + code + ")";
        try (InputStream input = connection.getErrorStream()) {
            if (input != null) {
                JSONObject result = new JSONObject(read(input));
                message = result.optString("msg", result.optString("message", message));
            }
        } catch (Exception ignored) { }
        throw new IOException(message);
    }

    private static String read(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(input, out, 2L * 1024 * 1024);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    static void copy(InputStream input, OutputStream output, long limit) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        for (int count; (count = input.read(buffer)) != -1;) {
            total += count;
            if (total > limit) throw new IOException("The file exceeds the size limit");
            output.write(buffer, 0, count);
        }
    }
}
