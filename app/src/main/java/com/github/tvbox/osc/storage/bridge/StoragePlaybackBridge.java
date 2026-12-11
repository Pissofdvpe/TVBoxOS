package com.github.tvbox.osc.storage.bridge;

import android.app.Activity;
import android.content.Intent;

import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.github.tvbox.osc.ui.activity.DetailActivity;

import java.util.ArrayList;
import java.util.List;

public final class StoragePlaybackBridge {
    public static final String EXTRA_STORAGE_PLAYLIST = "storagePlaylist";
    public static final String EXTRA_STORAGE_ENTRIES = "storageEntries";
    public static final String EXTRA_STORAGE_SELECTED_INDEX = "storageSelectedIndex";
    public static final String EXTRA_STORAGE_TITLE = "storageTitle";

    private StoragePlaybackBridge() {
    }

    public static void play(Activity activity, StorageDrive drive, StorageEntry entry, List<StorageEntry> directoryEntries) {
        ArrayList<StorageEntry> videos = new ArrayList<>();
        int selectedIndex = -1;
        if (directoryEntries != null) {
            for (StorageEntry candidate : directoryEntries) {
                if (candidate == null || candidate.directory || candidate.isParent || !candidate.isVideo()) continue;
                if (entry.path.equals(candidate.path)) selectedIndex = videos.size();
                videos.add(copyForPlayback(candidate));
            }
        }
        if (selectedIndex < 0) {
            selectedIndex = videos.size();
            videos.add(copyForPlayback(entry));
        }

        Intent intent = new Intent(activity, DetailActivity.class);
        intent.putExtra(EXTRA_STORAGE_PLAYLIST, true);
        intent.putExtra(EXTRA_STORAGE_ENTRIES, videos);
        intent.putExtra(EXTRA_STORAGE_SELECTED_INDEX, selectedIndex);
        intent.putExtra(EXTRA_STORAGE_TITLE, folderTitle(entry.parentPath));
        intent.putExtra("driveType", drive.type);
        intent.putExtra("driveId", drive.id);
        intent.putExtra("driveName", drive.name);
        intent.putExtra("configJson", drive.configJson);
        activity.runOnUiThread(() -> activity.startActivity(intent));
    }

    private static String folderTitle(String path) {
        if (path == null || path.isEmpty()) return "存储目录";
        String normalized = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        if (normalized.isEmpty()) return "存储目录";
        int separator = normalized.lastIndexOf('/');
        return separator >= 0 ? normalized.substring(separator + 1) : normalized;
    }

    private static StorageEntry copyForPlayback(StorageEntry source) {
        StorageEntry copy = new StorageEntry();
        copy.name = source.name;
        copy.path = source.path;
        copy.parentPath = source.parentPath;
        copy.fileType = source.fileType;
        copy.downloadSign = source.downloadSign;
        copy.directUrl = source.directUrl;
        copy.size = source.size;
        copy.lastModified = source.lastModified;
        copy.storageId = source.storageId;
        copy.storageType = source.storageType;
        return copy;
    }
}
