package com.github.tvbox.osc.storage.provider;

import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;

import java.io.IOException;
import java.util.List;
import java.util.Map;

public interface StorageProvider {
    List<StorageEntry> list(StorageDrive drive, String path) throws IOException;

    default void listProgressively(StorageDrive drive, String path, DirectoryLoadListener listener)
            throws IOException {
        List<StorageEntry> entries = list(drive, path);
        listener.onPage(entries, entries.size(), entries.size(), true);
    }

    String resolveFile(StorageDrive drive, StorageEntry entry) throws IOException;

    Map<String, String> headers();

    default Map<String, String> headersFor(String url) {
        return headers();
    }

    interface DirectoryLoadListener {
        void onPage(List<StorageEntry> entries, int loadedCount, long totalCount, boolean complete);
    }
}
