package io.lingua.workspace.storage;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class StorageCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(StorageCleanup.class);
    private final JdbcClient db;
    private final StorageService storage;

    public StorageCleanup(JdbcClient db, StorageService storage) {
        this.db = db;
        this.storage = storage;
    }

    public void enqueue(Collection<String> keys) {
        for (String key : keys) {
            db.sql("INSERT IGNORE INTO storage_cleanup(storage_key) VALUES (:key)").param("key", key).update();
        }
    }

    @Scheduled(fixedDelayString = "${workspace.storage.cleanup-delay-ms:10000}")
    public void removePendingFiles() {
        List<String> keys = db.sql("SELECT storage_key FROM storage_cleanup ORDER BY created_at LIMIT 200")
            .query(String.class).list();
        for (String key : keys) {
            try {
                storage.delete(key);
                db.sql("DELETE FROM storage_cleanup WHERE storage_key=:key").param("key", key).update();
            } catch (IOException ex) {
                LOG.warn("Storage cleanup failed for key {}", key, ex);
            }
        }
    }
}
