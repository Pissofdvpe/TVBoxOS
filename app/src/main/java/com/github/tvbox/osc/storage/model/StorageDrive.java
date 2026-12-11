package com.github.tvbox.osc.storage.model;

import androidx.room.Entity;
import androidx.room.PrimaryKey;

@Entity(tableName = "storageDrive")
public class StorageDrive {
    @PrimaryKey(autoGenerate = true)
    public int id;
    public String name;
    public int type;
    public String configJson;

    public static final int LOCAL = 0;
    public static final int WEBDAV = 1;
    public static final int ALIST = 2;
}
