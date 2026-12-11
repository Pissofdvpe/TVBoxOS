package com.github.tvbox.osc.storage.repository;

import com.github.tvbox.osc.data.AppDataManager;
import com.github.tvbox.osc.storage.model.FolderCoverCache;
import com.github.tvbox.osc.storage.model.StorageDrive;

import java.util.List;

public final class StorageRepository {
    private StorageRepository() {
    }

    public static List<StorageDrive> getDrives() {
        return AppDataManager.get().getStorageDriveDao().getAll();
    }

    public static void save(StorageDrive drive) {
        long id = AppDataManager.get().getStorageDriveDao().save(drive);
        if (drive.id == 0) drive.id = (int) id;
    }

    public static void clearFolderCovers(int id) {
        AppDataManager.get().getFolderCoverCacheDao().deleteForConnection(String.valueOf(id));
    }

    public static void delete(StorageDrive drive) {
        String connectionId = String.valueOf(drive.id);
        AppDataManager.get().getFolderCoverCacheDao().deleteForConnection(connectionId);
        AppDataManager.get().getStorageDriveDao().delete(drive.id);
    }

    public static FolderCoverCache getFolderCover(String connectionId, String path) {
        return AppDataManager.get().getFolderCoverCacheDao().get(connectionId, path);
    }

    public static void saveFolderCover(FolderCoverCache cache) {
        AppDataManager.get().getFolderCoverCacheDao().save(cache);
    }

    public static void invalidateFolderCovers(String connectionId, String path) {
        String prefix = path.endsWith("/") ? path : path + "/";
        AppDataManager.get().getFolderCoverCacheDao().deleteAtOrBelow(connectionId, path, prefix);
    }
}
