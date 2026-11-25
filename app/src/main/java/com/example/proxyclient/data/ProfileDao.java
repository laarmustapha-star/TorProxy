package com.example.proxyclient.data;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import java.util.List;

@Dao
public interface ProfileDao {

    @Query("SELECT * FROM profiles ORDER BY updatedAtEpochMs DESC")
    LiveData<List<ProfileEntity>> observeProfiles();

    @Query("SELECT * FROM profiles ORDER BY updatedAtEpochMs DESC")
    List<ProfileEntity> getAllProfilesSync();

    @Query("SELECT * FROM profiles WHERE lastUsed = 1 LIMIT 1")
    ProfileEntity getLastUsedProfileSync();

    @Query("SELECT * FROM profiles WHERE id = :id LIMIT 1")
    ProfileEntity getByIdSync(String id);

    @Query("SELECT COUNT(*) FROM profiles WHERE name = :name AND id != :excludeId")
    int countByNameExcludingId(String name, String excludeId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsert(ProfileEntity entity);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertAll(List<ProfileEntity> entities);

    @Query("UPDATE profiles SET lastUsed = CASE WHEN id = :id THEN 1 ELSE 0 END")
    void markLastUsed(String id);

    @Query("UPDATE profiles SET port = :port WHERE id = :id AND port = :expectedPort AND lower(trim(name)) LIKE 'dataimpulse%'")
    int updateRotatedPort(String id, int expectedPort, int port);

    @Query("DELETE FROM profiles WHERE id = :id")
    void deleteById(String id);
}
