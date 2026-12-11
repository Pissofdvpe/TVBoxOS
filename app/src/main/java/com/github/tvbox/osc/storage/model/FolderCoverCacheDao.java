package com.github.tvbox.osc.storage.model;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

@Dao
public interface FolderCoverCacheDao {
    @Query("SELECT * FROM folderCoverCache WHERE connectionId = :connectionId AND path = :path")
    FolderCoverCache get(String connectionId, String path);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void save(FolderCoverCache cache);

    @Query("DELETE FROM folderCoverCache WHERE connectionId = :connectionId")
    void deleteForConnection(String connectionId);

    @Query("DELETE FROM folderCoverCache WHERE connectionId = :connectionId AND (path = :path OR substr(path, 1, length(:pathPrefix)) = :pathPrefix)")
    void deleteAtOrBelow(String connectionId, String path, String pathPrefix);
}
