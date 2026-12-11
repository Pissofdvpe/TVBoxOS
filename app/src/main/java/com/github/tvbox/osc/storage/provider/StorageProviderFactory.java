package com.github.tvbox.osc.storage.provider;

import android.content.Context;

import com.github.tvbox.osc.storage.model.StorageDrive;

public final class StorageProviderFactory {
    private StorageProviderFactory() {
    }

    public static StorageProvider create(Context context, StorageDrive drive) {
        switch (drive.type) {
            case StorageDrive.LOCAL:
                return new LocalStorageProvider(context);
            case StorageDrive.WEBDAV:
                return new WebDavStorageProvider();
            case StorageDrive.ALIST:
                return new AlistStorageProvider();
            default:
                throw new IllegalArgumentException("Unknown storage type " + drive.type);
        }
    }
}
