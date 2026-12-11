package com.github.tvbox.osc.storage.provider;

import android.util.Base64;

import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.IOException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class WebDavStorageProvider implements StorageProvider {
    private static final MediaType XML = MediaType.parse("application/xml; charset=utf-8");
    private Map<String, String> headers = Collections.emptyMap();

    @Override
    public List<StorageEntry> list(StorageDrive drive, String path) throws IOException {
        JsonObject config = JsonParser.parseString(drive.configJson).getAsJsonObject();
        String base = trimSlash(config.get("url").getAsString());
        String targetPath = path == null || path.isEmpty()
                ? value(config, "initPath", "")
                : path;
        String requestUrl = base + encodePath(targetPath);
        Request.Builder request = new Request.Builder()
                .url(requestUrl)
                .method("PROPFIND", RequestBody.create(XML,
                        "<?xml version=\"1.0\"?><propfind xmlns=\"DAV:\"><allprop/></propfind>"))
                .header("Depth", "1");
        String username = value(config, "username", "");
        String password = value(config, "password", "");
        if (!username.isEmpty() || !password.isEmpty()) {
            String credentials = Base64.encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            headers = Collections.singletonMap("Authorization", "Basic " + credentials);
            request.header("Authorization", "Basic " + credentials);
        } else {
            headers = Collections.emptyMap();
        }
        List<StorageEntry> entries = new ArrayList<>();
        try (Response response = StorageHttpClient.get().newCall(request.build()).execute()) {
            if (!response.isSuccessful()) throw new IOException("WebDAV 请求失败（HTTP " + response.code() + "）");
            if (response.body() == null) throw new IOException("WebDAV 返回空响应");
            XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
            parser.setInput(response.body().byteStream(), "UTF-8");
            StorageEntry entry = null;
            boolean collection = false;
            for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = parser.getName().toLowerCase(Locale.ROOT);
                    if ("response".equals(tag)) {
                        entry = new StorageEntry();
                        collection = false;
                    } else if (entry != null && "collection".equals(tag)) {
                        collection = true;
                    } else if (entry != null && ("href".equals(tag) || "getlastmodified".equals(tag) || "getcontentlength".equals(tag))) {
                        String text = parser.nextText();
                        if ("href".equals(tag)) {
                            String decoded = decodePath(text);
                            String absolute = new URL(new URL(base + "/"), text).toString();
                            String pathPart = new URL(absolute).getPath();
                            String basePath = new URL(base).getPath();
                            if (basePath.endsWith("/")) basePath = basePath.substring(0, basePath.length() - 1);
                            String relative = pathPart.startsWith(basePath) ? pathPart.substring(basePath.length()) : pathPart;
                            String normalizedTarget = normalizePath(targetPath);
                            if (!normalizePath(decodePath(relative)).equals(normalizedTarget)) {
                                String trimmed = decoded.endsWith("/") ? decoded.substring(0, decoded.length() - 1) : decoded;
                                int slash = trimmed.lastIndexOf('/');
                                entry.name = slash >= 0 ? trimmed.substring(slash + 1) : trimmed;
                                entry.path = decodePath(relative);
                                entry.parentPath = targetPath;
                                entry.directUrl = absolute;
                            } else {
                                entry = null;
                            }
                        } else if ("getlastmodified".equals(tag)) {
                            entry.lastModified = parseDate(text);
                        } else {
                            try {
                                entry.size = Long.parseLong(text);
                            } catch (NumberFormatException ignored) {
                                entry.size = 0;
                            }
                        }
                    }
                } else if (event == XmlPullParser.END_TAG && entry != null && "response".equalsIgnoreCase(parser.getName())) {
                    entry.directory = collection;
                    if (entry.name != null && !entry.name.isEmpty()) {
                        entry.fileType = LocalStorageProvider.extension(entry.name);
                        if (!entry.directory && entry.isImage()) entry.thumbnailUrl = entry.directUrl;
                        entries.add(entry);
                    }
                    entry = null;
                }
            }
        } catch (Exception exception) {
            if (exception instanceof IOException) throw (IOException) exception;
            throw new IOException("无法解析 WebDAV 目录响应", exception);
        }
        return entries;
    }

    @Override
    public String resolveFile(StorageDrive drive, StorageEntry entry) {
        return entry.directUrl;
    }

    @Override
    public Map<String, String> headers() {
        return headers;
    }

    private static String value(JsonObject config, String key, String fallback) {
        return config.has(key) && !config.get(key).isJsonNull() ? config.get(key).getAsString() : fallback;
    }

    private static String trimSlash(String value) {
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }

    private static String encodePath(String path) {
        if (path == null || path.isEmpty()) return "/";
        StringBuilder result = new StringBuilder();
        for (String part : path.split("/", -1)) {
            if (result.length() > 0) result.append('/');
            try {
                result.append(java.net.URLEncoder.encode(part, "UTF-8").replace("+", "%20"));
            } catch (java.io.UnsupportedEncodingException exception) {
                throw new IllegalStateException(exception);
            }
        }
        return result.toString().startsWith("/") ? result.toString() : "/" + result;
    }

    private static String normalizePath(String path) {
        if (path == null || path.isEmpty()) return "/";
        String normalized = path.startsWith("/") ? path : "/" + path;
        while (normalized.length() > 1 && normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        return normalized;
    }

    private static String decodePath(String path) throws java.io.UnsupportedEncodingException {
        return URLDecoder.decode(path.replace("+", "%2B"), "UTF-8");
    }

    private static long parseDate(String value) {
        SimpleDateFormat format = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("GMT"));
        try {
            Date date = format.parse(value);
            return date == null ? 0 : date.getTime();
        } catch (ParseException ignored) {
            return 0;
        }
    }
}
