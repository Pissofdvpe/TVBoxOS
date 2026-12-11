package com.github.tvbox.osc.storage.provider;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class LocalStorageProvider implements StorageProvider {
    private final Context context;

    public LocalStorageProvider(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public List<StorageEntry> list(StorageDrive drive, String path) throws IOException {
        String config = drive.configJson == null ? "" : drive.configJson;
        String rootText = drive.name;
        if (!config.isEmpty()) {
            com.google.gson.JsonObject values = com.google.gson.JsonParser.parseString(config).getAsJsonObject();
            if (values.has("uri") && !values.get("uri").isJsonNull()) rootText = values.get("uri").getAsString();
        }
        if (rootText == null || rootText.isEmpty()) throw new IOException("本地存储路径为空，请重新添加目录");
        if (rootText.startsWith("content://")) return listDocumentTree(rootText, path);
        File directory = new File(path == null || path.isEmpty() ? rootText : path);
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("无法读取本地目录：" + directory);
        List<StorageEntry> result = new ArrayList<>();
        for (File child : children) {
            StorageEntry entry = new StorageEntry();
            entry.name = child.getName();
            entry.path = child.getAbsolutePath();
            entry.parentPath = directory.getAbsolutePath();
            entry.directory = child.isDirectory();
            entry.size = child.length();
            entry.lastModified = child.lastModified();
            entry.fileType = extension(child.getName());
            entry.directUrl = Uri.fromFile(child).toString();
            if (!entry.directory && entry.isImage()) entry.thumbnailUrl = entry.directUrl;
            result.add(entry);
        }
        return result;
    }

    private List<StorageEntry> listDocumentTree(String treeUriText, String path) throws IOException {
        Uri treeUri = Uri.parse(treeUriText);
        Uri parent = path == null || path.isEmpty() ? treeUri : Uri.parse(path);
        String parentId = treeUri.equals(parent)
                ? DocumentsContract.getTreeDocumentId(treeUri)
                : DocumentsContract.getDocumentId(parent);
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE};
        List<StorageEntry> result = new ArrayList<>();
        try (Cursor cursor = context.getContentResolver().query(childrenUri, columns, null, null, null)) {
            if (cursor == null) throw new IOException("无法读取已授权目录");
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                StorageEntry entry = new StorageEntry();
                entry.name = cursor.getString(1);
                entry.path = DocumentsContract.buildDocumentUriUsingTree(treeUri, id).toString();
                entry.parentPath = parent.toString();
                entry.directory = DocumentsContract.Document.MIME_TYPE_DIR.equals(cursor.getString(2));
                entry.lastModified = cursor.isNull(3) ? 0 : cursor.getLong(3);
                entry.size = cursor.isNull(4) ? 0 : cursor.getLong(4);
                entry.fileType = extension(entry.name);
                entry.directUrl = entry.path;
                if (!entry.directory && entry.isImage()) entry.thumbnailUrl = entry.directUrl;
                result.add(entry);
            }
        } catch (SecurityException exception) {
            throw new IOException("本地目录授权已失效，请重新添加该目录", exception);
        }
        return result;
    }

    @Override
    public String resolveFile(StorageDrive drive, StorageEntry entry) {
        return entry.directUrl;
    }

    @Override
    public Map<String, String> headers() {
        return Collections.emptyMap();
    }

    static String extension(String name) {
        int dot = name == null ? -1 : name.lastIndexOf('.');
        return dot >= 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : "";
    }
}
