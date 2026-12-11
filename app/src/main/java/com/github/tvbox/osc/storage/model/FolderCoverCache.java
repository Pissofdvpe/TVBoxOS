package com.github.tvbox.osc.storage.model;

import androidx.annotation.NonNull;
import androidx.room.Entity;

@Entity(tableName = "folderCoverCache", primaryKeys = {"connectionId", "path"})
public class FolderCoverCache {
    @NonNull
    public String connectionId = "";
    @NonNull
    public String path = "";
    public String coverRef;
    public String coverKind;
    public long updatedAt;
    public long lastModified;
}
