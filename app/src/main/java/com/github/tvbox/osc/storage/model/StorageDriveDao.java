package com.github.tvbox.osc.storage.model;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface StorageDriveDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    long save(StorageDrive drive);

    @Query("SELECT * FROM storageDrive ORDER BY id")
    List<StorageDrive> getAll();

    @Query("DELETE FROM storageDrive WHERE id = :id")
    void delete(int id);
}
