package io.lingua.workspace.ai;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.storage.StorageCleanup;
import io.lingua.workspace.storage.StorageService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

@Component
class RecognitionAudio {
    private static final long MAX_BYTES = 15L * 1024 * 1024;
    private final StorageService storage;
    private final StorageCleanup cleanup;

    RecognitionAudio(StorageService storage, StorageCleanup cleanup) {
        this.storage = storage;
        this.cleanup = cleanup;
    }

    private String key(long task) {
        return "recognition-audio/" + task + ".m4a";
    }

    void save(long task, MultipartFile audio) {
        if (audio.isEmpty() || audio.getSize() > MAX_BYTES || !"audio/mp4".equals(audio.getContentType())) {
            throw ApiException.badRequest("INVALID_RECOGNITION_AUDIO", "请选择不超过 15 MiB 的 M4A 音频片段");
        }
        String key = key(task);
        Path staging = null;
        try (var input = audio.getInputStream()) {
            Path directory = storage.resolve(key).getParent();
            Files.createDirectories(directory);
            staging = Files.createTempFile(directory, "excerpt-", ".tmp");
            Files.copy(input, staging, StandardCopyOption.REPLACE_EXISTING);
            storage.publish(staging, key);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not store recognition audio", failure);
        } finally {
            if (staging != null) {
                try { Files.deleteIfExists(staging); }
                catch (IOException ignored) {}
            }
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_COMMITTED) {
                    try { storage.delete(key); }
                    catch (IOException ignored) {}
                }
            }
        });
    }

    Path require(long task) {
        Path file = storage.resolve(key(task));
        if (!Files.isRegularFile(file)) throw ApiException.conflict("RECOGNITION_AUDIO_MISSING", "临时音频已失效，请在桌面版重新提交识别");
        return file;
    }

    void discard(long task) {
        cleanup.enqueue(List.of(key(task)));
    }
}
