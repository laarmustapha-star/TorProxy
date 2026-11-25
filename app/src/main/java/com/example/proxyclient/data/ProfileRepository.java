package com.example.proxyclient.data;

import androidx.lifecycle.LiveData;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ProfileRepository {

    private final ProfileDao profileDao;
    private static final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    public ProfileRepository(ProfileDao profileDao) {
        this.profileDao = profileDao;
    }

    public LiveData<List<ProfileEntity>> observeProfiles() {
        return profileDao.observeProfiles();
    }

    public void getAllProfiles(RepositoryCallback<List<ProfileEntity>> callback) {
        ioExecutor.execute(() -> callback.onResult(profileDao.getAllProfilesSync()));
    }

    public void getById(String id, RepositoryCallback<ProfileEntity> callback) {
        ioExecutor.execute(() -> callback.onResult(profileDao.getByIdSync(id)));
    }

    public void rotateSavedPort(String id, RepositoryCallback<Integer> callback) {
        ioExecutor.execute(() -> {
            int saved = 0;
            try {
                ProfileEntity entity = profileDao.getByIdSync(id);
                if (entity != null) {
                    int port;
                    do { port = java.util.concurrent.ThreadLocalRandom.current().nextInt(10000, 20001); }
                    while (port == entity.port);
                    if (profileDao.updateRotatedPort(id, entity.port, port) == 1) saved = port;
                }
            } catch (RuntimeException ignored) { }
            callback.onResult(saved);
        });
    }

    public void upsert(ProfileEntity entity, Runnable onComplete) {
        ioExecutor.execute(() -> {
            long now = System.currentTimeMillis();
            if (entity.id == null || entity.id.trim().isEmpty()) {
                entity.id = UUID.randomUUID().toString();
                entity.createdAtEpochMs = now;
            }
            entity.updatedAtEpochMs = now;
            profileDao.upsert(entity);
            profileDao.markLastUsed(entity.id);
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void upsertAll(List<ProfileEntity> entities, Runnable onComplete) {
        ioExecutor.execute(() -> {
            long now = System.currentTimeMillis();
            for (ProfileEntity entity : entities) {
                if (entity.id == null || entity.id.trim().isEmpty()) {
                    entity.id = UUID.randomUUID().toString();
                    entity.createdAtEpochMs = now;
                }
                entity.updatedAtEpochMs = now;
            }
            profileDao.upsertAll(entities);
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void markLastUsed(String id, Runnable onComplete) {
        ioExecutor.execute(() -> {
            profileDao.markLastUsed(id);
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void delete(String id, Runnable onComplete) {
        ioExecutor.execute(() -> {
            profileDao.deleteById(id);
            if (onComplete != null) {
                onComplete.run();
            }
        });
    }

    public void getLastUsed(RepositoryCallback<ProfileEntity> callback) {
        ioExecutor.execute(() -> callback.onResult(profileDao.getLastUsedProfileSync()));
    }

    public void nameExists(String candidateName, String excludeId, RepositoryCallback<Boolean> callback) {
        ioExecutor.execute(() -> callback.onResult(profileDao.countByNameExcludingId(candidateName, excludeId) > 0));
    }

    public interface RepositoryCallback<T> {
        void onResult(T value);
    }
}
