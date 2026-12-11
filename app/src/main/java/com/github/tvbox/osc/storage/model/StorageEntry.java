package com.github.tvbox.osc.storage.model;

import java.io.Serializable;

public class StorageEntry implements Serializable {
    public String name;
    public String path;
    public String parentPath;
    public String fileType;
    public String thumbnailUrl;
    public String downloadSign;
    public String rawUrl;
    public String directUrl;
    public String configJson;
    public long size;
    public long lastModified;
    public int storageId;
    public int storageType;
    public boolean directory;
    public boolean storageRoot;
    public boolean isParent;
    public boolean thumbnailRetried;
    public boolean signedThumbnailFallback;

    public boolean isImage() {
        if (fileType == null) return false;
        switch (fileType.toLowerCase(java.util.Locale.ROOT)) {
            case "jpg":
            case "jpeg":
            case "png":
            case "gif":
            case "webp":
            case "bmp":
            case "heic":
            case "heif":
            case "avif":
                return true;
            default:
                return false;
        }
    }

    public boolean isVideo() {
        if (fileType == null) return false;
        switch (fileType.toLowerCase(java.util.Locale.ROOT)) {
            case "mp4":
            case "mkv":
            case "avi":
            case "mov":
            case "wmv":
            case "flv":
            case "m3u8":
            case "mpg":
            case "mpeg":
            case "ts":
            case "webm":
            case "m4v":
                return true;
            default:
                return false;
        }
    }
}
