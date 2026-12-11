package com.github.tvbox.osc.storage.thumbnail;

import com.github.tvbox.osc.storage.model.StorageDrive;
import com.github.tvbox.osc.storage.model.StorageEntry;
import com.github.tvbox.osc.storage.provider.StorageProvider;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class FolderCoverResolver {
    private static final int MAX_DIRECTORIES = 1;
    private static final int MAX_DEPTH = 0;

    private FolderCoverResolver() {
    }

    public static String findCover(StorageProvider provider, StorageDrive drive, StorageEntry folder) throws IOException {
        ArrayDeque<Node> pending = new ArrayDeque<>();
        pending.add(new Node(folder.path, 0));
        int visited = 0;
        while (!pending.isEmpty() && visited < MAX_DIRECTORIES) {
            Node node = pending.removeFirst();
            List<StorageEntry> entries = provider.list(drive, node.path);
            visited++;
            List<StorageEntry> media = new ArrayList<>();
            List<StorageEntry> directories = new ArrayList<>();
            boolean hasNonDirectoryFiles = false;
            for (StorageEntry entry : entries) {
                if (entry.directory) directories.add(entry);
                else {
                    hasNonDirectoryFiles = true;
                    if (entry.isImage() || entry.isVideo()) media.add(entry);
                }
            }
            Collections.sort(media, Comparator.comparing(item -> item.name == null ? "" : item.name.toLowerCase(java.util.Locale.ROOT)));
            for (StorageEntry entry : media) {
                if (entry.isVideo() && entry.thumbnailUrl != null && !entry.thumbnailUrl.isEmpty()) {
                    return entry.thumbnailUrl;
                }
            }
            for (StorageEntry entry : media) {
                if (entry.isImage()) {
                    return entry.thumbnailUrl != null ? entry.thumbnailUrl : entry.directUrl;
                }
            }
            if (!hasNonDirectoryFiles && node.depth < MAX_DEPTH) {
                for (StorageEntry directory : directories) pending.addLast(new Node(directory.path, node.depth + 1));
            }
        }
        return null;
    }

    private static final class Node {
        final String path;
        final int depth;

        Node(String path, int depth) {
            this.path = path;
            this.depth = depth;
        }
    }
}
