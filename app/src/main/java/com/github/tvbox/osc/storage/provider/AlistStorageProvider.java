package com.github.tvbox.osc.storage.provider;

import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class AlistStorageProvider implements StorageProvider {
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private String baseUrl;
    private String username;
    private String loginPassword;
    private String pathPassword;
    private volatile String token;
    private volatile Map<String, String> authorizationHeaders = Collections.emptyMap();
    private int version;

    @Override
    public synchronized List<StorageEntry> list(StorageDrive drive, String path) throws IOException {
        configure(drive);
        if (version == 0) detectVersion();
        String currentPath = path == null || path.isEmpty() ? configInitPath(drive) : path;
        return version == 2 ? listV2(currentPath) : listV3(currentPath, true);
    }

    @Override
    public synchronized void listProgressively(StorageDrive drive, String path, DirectoryLoadListener listener)
            throws IOException {
        configure(drive);
        if (version == 0) detectVersion();
        String currentPath = path == null || path.isEmpty() ? configInitPath(drive) : path;
        if (version == 2) listV2(currentPath, listener);
        else listV3(currentPath, true, listener);
    }

    private void configure(StorageDrive drive) {
        JsonObject config = JsonParser.parseString(drive.configJson).getAsJsonObject();
        baseUrl = trimSlash(value(config, "url", ""));
        username = value(config, "username", "");
        loginPassword = value(config, "loginPassword", username.isEmpty() ? "" : value(config, "password", ""));
        pathPassword = value(config, "pathPassword", value(config, "password", ""));
    }

    private String configInitPath(StorageDrive drive) {
        JsonObject config = JsonParser.parseString(drive.configJson).getAsJsonObject();
        String path = value(config, "initPath", "");
        return path.startsWith("/") ? path : "/" + path;
    }

    private void detectVersion() throws IOException {
        JsonObject response = getJson(baseUrl + "/api/public/settings", null);
        JsonElement data = response.get("data");
        if (data != null && data.isJsonPrimitive() && data.getAsJsonPrimitive().isString()) {
            try {
                data = JsonParser.parseString(data.getAsString());
            } catch (Exception ignored) {
                data = null;
            }
        }
        version = data != null && data.isJsonArray() ? 2 : 3;
    }

    private List<StorageEntry> listV3(String path, boolean retry) throws IOException {
        return listV3(path, retry, null);
    }

    private List<StorageEntry> listV3(String path, boolean retry, DirectoryLoadListener listener) throws IOException {
        ensureToken();
        List<StorageEntry> result = new ArrayList<>();
        int mediaWithThumbnail = 0;
        int mediaWithoutThumbnail = 0;
        int page = 1;
        final int perPage = 100;
        String providerClass = "unknown";
        while (page <= 1000) {
            JsonObject body = new JsonObject();
            body.addProperty("path", path.isEmpty() ? "/" : path);
            body.addProperty("password", pathPassword);
            body.addProperty("page", page);
            body.addProperty("per_page", perPage);
            body.addProperty("refresh", false);
            JsonObject response = postDirectoryJson(baseUrl + "/api/fs/list", body, token);
            int code = intValue(response, "code", 0);
            if (code == 401 || code == 403) {
                if (retry) {
                    clearToken();
                    return listV3(path, false, listener);
                }
                throw new IOException("AList 登录已失效，请检查账号密码");
            }
            if (code != 200) throw new IOException("AList 列目录失败（业务码 " + code + "）：" + value(response, "message", "未知错误"));
            JsonObject data = objectValue(response, "data");
            JsonArray content = data == null ? null : arrayValue(data, "content");
            if (content == null) {
                if (listener != null) listener.onPage(Collections.emptyList(), result.size(), result.size(), true);
                break;
            }
            providerClass = providerClass(data);
            List<StorageEntry> pageEntries = new ArrayList<>();
            for (JsonElement element : content) {
                if (!element.isJsonObject()) continue;
                StorageEntry entry = parseV3Entry(element.getAsJsonObject(), path);
                result.add(entry);
                pageEntries.add(entry);
                if (!entry.directory && (entry.isImage() || entry.isVideo())) {
                    if (entry.thumbnailUrl == null || entry.thumbnailUrl.isEmpty()) mediaWithoutThumbnail++;
                    else mediaWithThumbnail++;
                }
            }
            android.util.Log.d("StorageAListPerf", "v3 list page=" + page + "; entries=" + content.size());
            long total = longValue(data, "total", 0);
            boolean complete = content.size() < perPage || (total > 0 && result.size() >= total);
            if (listener != null) listener.onPage(pageEntries, result.size(), total, complete);
            if (complete) break;
            page++;
        }
        if (page > 1000) throw new IOException("AList 目录超过分页读取上限");
        android.util.Log.d("StorageAListPerf", "v3 media thumbnails: provider=" + providerClass
                + "; available=" + mediaWithThumbnail
                + "; missing=" + mediaWithoutThumbnail);
        return result;
    }

    private List<StorageEntry> listV2(String path) throws IOException {
        return listV2(path, null);
    }

    private List<StorageEntry> listV2(String path, DirectoryLoadListener listener) throws IOException {
        List<StorageEntry> result = new ArrayList<>();
        int mediaWithThumbnail = 0;
        int mediaWithoutThumbnail = 0;
        int page = 1;
        final int perPage = 100;
        while (page <= 1000) {
            JsonObject body = new JsonObject();
            body.addProperty("path", path.isEmpty() ? "/" : path);
            body.addProperty("password", pathPassword);
            body.addProperty("page_num", page);
            body.addProperty("page_size", perPage);
            JsonObject response = postDirectoryJson(baseUrl + "/api/public/path", body, null);
            if (intValue(response, "code", 0) != 200) {
                throw new IOException("AList v2 列目录失败（业务码 " + intValue(response, "code", 0) + "）");
            }
            JsonObject data = objectValue(response, "data");
            JsonArray files = data == null ? null : arrayValue(data, "files");
            if (files == null) {
                if (listener != null) listener.onPage(Collections.emptyList(), result.size(), 0, true);
                break;
            }
            List<StorageEntry> pageEntries = new ArrayList<>();
            for (JsonElement element : files) {
                if (!element.isJsonObject()) continue;
                JsonObject item = element.getAsJsonObject();
                StorageEntry entry = new StorageEntry();
                entry.name = value(item, "name", "");
                entry.directory = intValue(item, "type", 0) == 1;
                entry.path = joinPath(path, entry.name);
                entry.parentPath = path;
                entry.fileType = LocalStorageProvider.extension(entry.name);
                entry.directUrl = value(item, "url", null);
                entry.thumbnailUrl = absoluteThumb(value(item, "thumb", null));
                entry.downloadSign = value(item, "sign", null);
                if (entry.thumbnailUrl == null && entry.isImage()) {
                    entry.thumbnailUrl = entry.directUrl != null ? entry.directUrl : downloadUrl(entry.path, entry.downloadSign);
                }
                entry.lastModified = parseDate(value(item, "updated_at", ""));
                if (!entry.directory && (entry.isImage() || entry.isVideo())) {
                    if (entry.thumbnailUrl == null || entry.thumbnailUrl.isEmpty()) mediaWithoutThumbnail++;
                    else mediaWithThumbnail++;
                }
                result.add(entry);
                pageEntries.add(entry);
            }
            android.util.Log.d("StorageAListPerf", "v2 list page=" + page + "; entries=" + files.size());
            boolean complete = files.size() < perPage;
            if (listener != null) listener.onPage(pageEntries, result.size(), 0, complete);
            if (complete) break;
            page++;
        }
        if (page > 1000) throw new IOException("AList v2 目录超过分页读取上限");
        android.util.Log.d("StorageAListPerf", "v2 media thumbnails: available=" + mediaWithThumbnail
                + "; missing=" + mediaWithoutThumbnail);
        return result;
    }

    private StorageEntry parseV3Entry(JsonObject item, String parent) throws IOException {
        StorageEntry entry = new StorageEntry();
        entry.name = value(item, "name", "");
        entry.directory = boolValue(item, "is_dir");
        entry.path = joinPath(parent, entry.name);
        entry.parentPath = parent;
        entry.size = longValue(item, "size", 0);
        entry.lastModified = parseDate(value(item, "modified", ""));
        entry.fileType = LocalStorageProvider.extension(entry.name);
        entry.downloadSign = value(item, "sign", null);
        entry.rawUrl = value(item, "raw_url", null);
        entry.thumbnailUrl = withSign(absoluteThumb(value(item, "thumb", null)), entry.downloadSign);
        if (entry.thumbnailUrl == null && entry.isImage()) {
            entry.thumbnailUrl = entry.rawUrl != null ? entry.rawUrl : downloadUrl(entry.path, entry.downloadSign);
        }
        return entry;
    }

    @Override
    public synchronized String resolveFile(StorageDrive drive, StorageEntry entry) throws IOException {
        configure(drive);
        if (version == 0) detectVersion();
        if (version == 2 && entry.directUrl != null && !entry.directUrl.isEmpty()) return entry.directUrl;
        if (version == 2) return downloadUrl(entry.path, entry.downloadSign);
        JsonObject body = new JsonObject();
        body.addProperty("path", entry.path);
        body.addProperty("password", pathPassword);
        JsonObject response = getFileInfo(body, true);
        JsonObject data = objectValue(response, "data");
        if (data == null) throw new IOException("AList 未返回文件直链");
        String rawUrl = value(data, "raw_url", value(data, "url", null));
        String sign = value(data, "sign", entry.downloadSign);
        entry.rawUrl = rawUrl;
        entry.downloadSign = sign;
        if (rawUrl != null && rawUrl.startsWith("http")) return rawUrl;
        return downloadUrl(entry.path, sign);
    }

    public synchronized String resolveSignedUrl(StorageDrive drive, StorageEntry entry) throws IOException {
        configure(drive);
        if (version == 0) detectVersion();
        if (version == 2) return downloadUrl(entry.path, entry.downloadSign);
        JsonObject body = new JsonObject();
        body.addProperty("path", entry.path);
        body.addProperty("password", pathPassword);
        JsonObject data = objectValue(getFileInfo(body, true), "data");
        if (data == null) throw new IOException("AList 未返回文件签名");
        entry.downloadSign = value(data, "sign", entry.downloadSign);
        return downloadUrl(entry.path, entry.downloadSign);
    }

    private JsonObject getFileInfo(JsonObject body, boolean retry) throws IOException {
        ensureToken();
        JsonObject response = postJson(baseUrl + "/api/fs/get", body, token);
        int code = intValue(response, "code", 0);
        if ((code == 401 || code == 403) && retry) {
            clearToken();
            return getFileInfo(body, false);
        }
        if (code != 200) throw new IOException("AList 获取文件信息失败（业务码 " + code + "）");
        return response;
    }

    private void ensureToken() throws IOException {
        if (version == 2 || token != null) return;
        if (username.isEmpty()) return;
        if (loginPassword.isEmpty()) throw new IOException("AList v3 登录密码不能为空");
        JsonObject body = new JsonObject();
        body.addProperty("username", username);
        body.addProperty("password", loginPassword);
        JsonObject response = postJson(baseUrl + "/api/auth/login", body, null);
        if (intValue(response, "code", 0) != 200) throw new IOException("AList 登录失败：" + value(response, "message", "请检查账号密码"));
        JsonObject data = objectValue(response, "data");
        token = data == null ? null : value(data, "token", null);
        if (token == null || token.isEmpty()) throw new IOException("AList 登录响应缺少 token");
        authorizationHeaders = Collections.singletonMap("Authorization", token);
    }

    private JsonObject getJson(String url, String authorization) throws IOException {
        Request.Builder request = new Request.Builder().url(url).get().header("Accept", "application/json");
        if (authorization != null) request.header("Authorization", authorization);
        return execute(request.build());
    }

    private JsonObject postJson(String url, JsonObject body, String authorization) throws IOException {
        Request.Builder request = new Request.Builder().url(url)
                .post(RequestBody.create(JSON, body.toString()))
                .header("Accept", "application/json");
        if (authorization != null) request.header("Authorization", authorization);
        return execute(request.build());
    }

    private JsonObject postDirectoryJson(String url, JsonObject body, String authorization) throws IOException {
        Request.Builder request = new Request.Builder().url(url)
                .post(RequestBody.create(JSON, body.toString()))
                .header("Accept", "application/json");
        if (authorization != null) request.header("Authorization", authorization);
        return execute(request.build(), StorageHttpClient.getDirectoryClient());
    }

    private JsonObject execute(Request request) throws IOException {
        return execute(request, StorageHttpClient.get());
    }

    private JsonObject execute(Request request, okhttp3.OkHttpClient client) throws IOException {
        long startedAt = android.os.SystemClock.elapsedRealtime();
        try (Response response = client.newCall(request).execute()) {
            long headersAt = android.os.SystemClock.elapsedRealtime();
            if (!response.isSuccessful()) throw new IOException("AList HTTP 请求失败（HTTP " + response.code() + "）");
            if (response.body() == null) throw new IOException("AList 返回空响应");
            try {
                String responseBody = response.body().string();
                long bodyReadAt = android.os.SystemClock.elapsedRealtime();
                JsonObject result = JsonParser.parseString(responseBody).getAsJsonObject();
                long parsedAt = android.os.SystemClock.elapsedRealtime();
                android.util.Log.d("StorageAListPerf", request.url().encodedPath()
                        + " responseMs=" + (headersAt - startedAt)
                        + "; bodyReadMs=" + (bodyReadAt - headersAt)
                        + "; jsonParseMs=" + (parsedAt - bodyReadAt)
                        + "; bytes=" + responseBody.length());
                return result;
            } catch (RuntimeException exception) {
                throw new IOException("AList 返回了无效 JSON", exception);
            }
        } catch (IOException exception) {
            android.util.Log.d("StorageAListPerf", request.url().encodedPath() + " failed after "
                    + (android.os.SystemClock.elapsedRealtime() - startedAt) + " ms");
            throw exception;
        }
    }

    private String absoluteThumb(String thumb) {
        if (thumb == null || thumb.isEmpty()) return null;
        try {
            return new URL(new URL(baseUrl + "/"), thumb).toString();
        } catch (Exception exception) {
            return null;
        }
    }

    private String withSign(String url, String sign) {
        if (url == null || sign == null || sign.isEmpty()) return url;
        okhttp3.HttpUrl thumbUrl = okhttp3.HttpUrl.parse(url);
        okhttp3.HttpUrl alistUrl = baseUrl == null ? null : okhttp3.HttpUrl.parse(baseUrl);
        if (thumbUrl == null || alistUrl == null
                || !thumbUrl.scheme().equals(alistUrl.scheme())
                || !thumbUrl.host().equals(alistUrl.host())
                || thumbUrl.port() != alistUrl.port()
                || thumbUrl.queryParameter("sign") != null) {
            return url;
        }
        return thumbUrl.newBuilder().addQueryParameter("sign", sign).build().toString();
    }

    private String downloadUrl(String path, String sign) throws IOException {
        StringBuilder url = new StringBuilder(baseUrl).append("/d");
        for (String part : path.split("/", -1)) {
            if (!part.isEmpty()) url.append('/').append(encode(part));
        }
        if (sign != null && !sign.isEmpty()) url.append("?sign=").append(encode(sign));
        return url.toString();
    }

    private static String joinPath(String parent, String name) {
        String left = parent == null || parent.isEmpty() || "/".equals(parent) ? "" : parent.replaceAll("/+$", "");
        return left + "/" + name;
    }

    private static String providerClass(JsonObject data) {
        String provider = value(data, "provider", "").toLowerCase(Locale.ROOT);
        if (provider.contains("115")) return "115";
        if (provider.contains("quark") || provider.contains("夸克")) return "quark";
        if (provider.contains("aliyun") || provider.contains("阿里")) return "aliyun";
        return provider.isEmpty() ? "unknown" : "other";
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20");
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String trimSlash(String value) {
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }

    private static String value(JsonObject object, String key, String fallback) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : fallback;
    }

    private static int intValue(JsonObject object, String key, long fallback) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsInt() : (int) fallback;
        } catch (RuntimeException ignored) {
            return (int) fallback;
        }
    }

    private static long longValue(JsonObject object, String key, long fallback) {
        try {
            return object != null && object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsLong() : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static boolean boolValue(JsonObject object, String key) {
        try {
            return object.has(key) && object.get(key).getAsBoolean();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static JsonObject objectValue(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && object.get(key).isJsonObject() ? object.getAsJsonObject(key) : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static JsonArray arrayValue(JsonObject object, String key) {
        try {
            return object != null && object.has(key) && object.get(key).isJsonArray() ? object.getAsJsonArray(key) : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static long parseDate(String value) {
        if (value == null || value.isEmpty()) return 0;
        String[] patterns = {"yyyy-MM-dd'T'HH:mm:ss'Z'", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss"};
        for (String pattern : patterns) {
            SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
            format.setTimeZone(TimeZone.getTimeZone("UTC"));
            try {
                Date date = format.parse(value);
                if (date != null) return date.getTime();
            } catch (ParseException ignored) {
            }
        }
        return 0;
    }

    @Override
    public Map<String, String> headers() {
        return authorizationHeaders;
    }

    @Override
    public Map<String, String> headersFor(String url) {
        okhttp3.HttpUrl requestUrl = url == null ? null : okhttp3.HttpUrl.parse(url);
        okhttp3.HttpUrl alistUrl = baseUrl == null ? null : okhttp3.HttpUrl.parse(baseUrl);
        if (requestUrl == null || alistUrl == null
                || !requestUrl.scheme().equals(alistUrl.scheme())
                || !requestUrl.host().equals(alistUrl.host())
                || requestUrl.port() != alistUrl.port()) {
            return Collections.emptyMap();
        }
        return authorizationHeaders;
    }

    private void clearToken() {
        token = null;
        authorizationHeaders = Collections.emptyMap();
    }
}
