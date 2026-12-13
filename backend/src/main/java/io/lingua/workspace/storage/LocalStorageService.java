package io.lingua.workspace.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class LocalStorageService implements StorageService {
    private final Path root;

    public LocalStorageService(@Value("${workspace.storage.root:./data/media}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @Override
    public Path resolve(String key) {
        if (key == null || !key.matches("[a-zA-Z0-9_/-]+(?:\\.[a-zA-Z0-9]+)?")) {
            throw new IllegalArgumentException("Invalid storage key");
        }
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root) || path.equals(root)) throw new IllegalArgumentException("Invalid storage key");
        return path;
    }

    @Override
    public void publish(Path source, String key) throws IOException {
        Path target = resolve(key);
        Files.createDirectories(target.getParent());
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public void delete(String key) throws IOException {
        Files.deleteIfExists(resolve(key));
    }
}
