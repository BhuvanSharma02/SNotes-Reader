package local.snotes.companion;

import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;

final class DriveStore implements SyncStore {
    interface Token { String get() throws Exception; }
    private static final String API = "https://www.googleapis.com";
    private static final String FILES = "/drive/v3/files";
    private static final String FOLDER = "application/vnd.google-apps.folder";
    private static final String MEDIA = "application/octet-stream";
    private static final String KEY = "notesReaderKey";
    private static final int CHUNK = 4 * 1024 * 1024;
    private final Token authorization;
    private final String accountId;
    private String folderId;
    private final java.util.Map<String, String> subfolders = new java.util.HashMap<>();

    DriveStore(String accountId, Token authorization) {
        this.accountId = accountId;
        this.authorization = authorization;
    }

    static JSONObject user(String token) throws Exception {
        DriveStore drive = new DriveStore("", () -> token);
        return drive.json("GET", "/drive/v3/about?fields=user(permissionId,emailAddress)", null)
                .getJSONObject("user");
    }

    @Override public String account() throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(("drive:" + accountId).getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(hash, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    @Override public JSONArray list() throws Exception {
        JSONArray notes = new JSONArray();
        Set<String> seen = new HashSet<>();
        String pageToken = "";
        do {
            JSONObject page = find("trashed = false and mimeType != '" + FOLDER + "'",
                    "nextPageToken,files(id,name,version,appProperties)", pageToken);
            JSONArray files = page.getJSONArray("files");
            for (int i = 0; i < files.length(); i++) {
                JSONObject file = files.getJSONObject(i);
                JSONObject properties = file.optJSONObject("appProperties");
                if (properties == null) continue;
                String folder = properties.optString("notesReaderSection");
                if (!folder.isEmpty() && !Cloud.validFolder(folder)) continue;
                String key = Cloud.noteKey(folder, file.optString("name"));
                if (!lookupKey(key).equals(properties.optString(KEY))) continue;
                if (Cloud.validKey(key) && seen.add(key)) {
                    notes.put(new JSONObject().put("name", key)
                            .put("updated_at", file.getString("id") + ":" + file.getString("version")));
                }
            }
            pageToken = page.optString("nextPageToken");
        } while (!pageToken.isEmpty());
        return notes;
    }

    private JSONObject find(String query, String fields, String pageToken) throws Exception {
        String path = FILES + "?q=" + encode(query) + "&fields=" + encode(fields) + "&pageSize=100&orderBy=modifiedTime%20desc";
        return json("GET", path + (pageToken.isEmpty() ? "" : "&pageToken=" + encode(pageToken)), null);
    }

    private String findId(String query) throws Exception {
        String pageToken = "";
        do {
            JSONObject page = find("trashed = false and " + query, "nextPageToken,files(id)", pageToken);
            JSONArray files = page.getJSONArray("files");
            if (files.length() > 0) return checkedId(files.getJSONObject(0).getString("id"));
            pageToken = page.optString("nextPageToken");
        } while (!pageToken.isEmpty());
        return "";
    }

    private String noteId(String key) throws Exception {
        if (!Cloud.validKey(key)) throw new IOException("Invalid note name");
        return findId("appProperties has { key='" + KEY + "' and value='" + lookupKey(key) + "' }");
    }

    private String folder() throws Exception {
        if (folderId != null) return folderId;
        folderId = findId("mimeType='" + FOLDER + "' and appProperties has { key='notesReaderFolder' and value='1' }");
        if (folderId.isEmpty()) {
            JSONObject body = new JSONObject().put("name", "SNote Reader").put("mimeType", FOLDER)
                    .put("appProperties", new JSONObject().put("notesReaderFolder", "1"));
            folderId = checkedId(json("POST", FILES + "?fields=id", body).getString("id"));
        }
        return folderId;
    }

    private String destination(String name) throws Exception {
        String root = folder();
        if (name.isEmpty()) return root;
        if (subfolders.containsKey(name)) return subfolders.get(name);
        String marker = lookupKey(name);
        String id = findId("'" + root + "' in parents and mimeType='" + FOLDER
                + "' and appProperties has { key='notesReaderSectionId' and value='" + marker + "' }");
        if (id.isEmpty()) {
            JSONObject body = new JSONObject().put("name", name).put("mimeType", FOLDER)
                    .put("parents", new JSONArray().put(root))
                    .put("appProperties", new JSONObject().put("notesReaderSectionId", marker));
            id = checkedId(json("POST", FILES + "?fields=id", body).getString("id"));
        }
        subfolders.put(name, id);
        return id;
    }

    @Override public void upload(String key, File file, Progress progress) throws Exception {
        long size = file.length();
        if (size <= 0 || size > Cloud.LIMIT) throw new IOException("Notes must be at most 128 MiB");
        String id = noteId(key);
        // Drive limits appProperties values to 124 bytes total per key/value; use the hash for indexing.
        String section = Cloud.folderName(key);
        JSONObject properties = new JSONObject().put(KEY, lookupKey(key));
        if (!section.isEmpty()) properties.put("notesReaderSection", section);
        JSONObject metadata = new JSONObject().put("name", Cloud.filename(key)).put("mimeType", Cloud.filename(key).toLowerCase(java.util.Locale.ROOT).endsWith(".pdf") ? "application/pdf" : MEDIA)
                .put("appProperties", properties);
        if (id.isEmpty()) metadata.put("parents", new JSONArray().put(destination(section)));
        String path = "/upload" + FILES + (id.isEmpty() ? "" : "/" + id) + "?uploadType=resumable";
        HttpURLConnection init = connect(API + path, authorization.get());
        String session;
        try {
            init.setRequestMethod(id.isEmpty() ? "POST" : "PATCH");
            init.setRequestProperty("X-Upload-Content-Type", metadata.getString("mimeType"));
            init.setRequestProperty("X-Upload-Content-Length", Long.toString(size));
            writeJson(init, metadata);
            check(init);
            session = init.getHeaderField("Location");
            if (session == null || !session.startsWith(API + "/upload/drive/v3/files")) {
                throw new IOException("Google Drive returned an invalid upload session");
            }
        } finally { init.disconnect(); }

        try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
            byte[] buffer = new byte[65536];
            for (long offset = 0; offset < size;) {
                long end = Math.min(size, offset + CHUNK);
                HttpURLConnection chunk = connect(session, authorization.get());
                try {
                    chunk.setRequestMethod("PUT");
                    chunk.setDoOutput(true);
                    chunk.setRequestProperty("Content-Type", metadata.getString("mimeType"));
                    chunk.setRequestProperty("Content-Range", "bytes " + offset + "-" + (end - 1) + "/" + size);
                    chunk.setFixedLengthStreamingMode(end - offset);
                    input.seek(offset);
                    try (OutputStream out = chunk.getOutputStream()) {
                        for (long left = end - offset; left > 0;) {
                            int amount = (int) Math.min(buffer.length, left);
                            input.readFully(buffer, 0, amount);
                            out.write(buffer, 0, amount);
                            left -= amount;
                        }
                    }
                    int code = chunk.getResponseCode();
                    if (code == 308) {
                        String range = chunk.getHeaderField("Range");
                        long accepted = range != null && range.matches("bytes=0-[0-9]+")
                                ? Long.parseLong(range.substring(8)) + 1 : 0;
                        if (accepted <= offset || accepted > end || accepted >= size) {
                            throw new IOException("Google Drive did not confirm this upload chunk");
                        }
                        offset = accepted;
                    } else {
                        check(chunk);
                        if (end != size) throw new IOException("Google Drive ended the upload early");
                        offset = size;
                    }
                    progress.transferred(offset);
                } finally { chunk.disconnect(); }
            }
        }
    }

    @Override public void download(String key, File file) throws Exception {
        String id = noteId(key);
        if (id.isEmpty()) throw new IOException("Note is no longer available in Google Drive");
        HttpURLConnection request = connect(API + FILES + "/" + id + "?alt=media", authorization.get());
        try {
            check(request);
            try (InputStream input = request.getInputStream(); OutputStream out = new FileOutputStream(file)) {
                Cloud.copy(input, out, Cloud.LIMIT);
            }
        } finally { request.disconnect(); }
    }

    private static String lookupKey(String key) throws Exception {
        return Base64.encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(key.getBytes(StandardCharsets.UTF_8)), Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    private JSONObject json(String method, String path, JSONObject body) throws Exception {
        HttpURLConnection request = connect(API + path, authorization.get());
        try {
            request.setRequestMethod(method);
            if (body != null) writeJson(request, body);
            check(request);
            try (InputStream input = request.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Cloud.copy(input, out, 2L * 1024 * 1024);
                return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally { request.disconnect(); }
    }

    private static HttpURLConnection connect(String url, String token) throws IOException {
        HttpURLConnection request = (HttpURLConnection) new URL(url).openConnection();
        request.setInstanceFollowRedirects(false);
        request.setUseCaches(false);
        request.setConnectTimeout(10000);
        request.setReadTimeout(45000);
        request.setRequestProperty("Authorization", "Bearer " + token);
        return request;
    }

    private static void writeJson(HttpURLConnection request, JSONObject body) throws IOException {
        byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
        request.setDoOutput(true);
        request.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        request.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream output = request.getOutputStream()) { output.write(bytes); }
    }

    private static void check(HttpURLConnection request) throws Exception {
        int code = request.getResponseCode();
        if (code >= 200 && code < 300) return;
        String message = "Google Drive request failed (" + code + ")";
        try (InputStream input = request.getErrorStream()) {
            if (input != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Cloud.copy(input, out, 8192);
                JSONObject error = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8)).optJSONObject("error");
                if (error != null) message = error.optString("message", message);
            }
        } catch (Exception ignored) { }
        throw new IOException(message);
    }

    private static String checkedId(String id) throws IOException {
        if (!id.matches("[A-Za-z0-9_-]+")) throw new IOException("Invalid Google Drive file identifier");
        return id;
    }

    private static String encode(String value) throws UnsupportedEncodingException {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    }
}
