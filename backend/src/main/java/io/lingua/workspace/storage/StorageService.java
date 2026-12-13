package io.lingua.workspace.storage;

import java.io.IOException;
import java.nio.file.Path;

public interface StorageService {
    Path resolve(String key);
    void publish(Path source, String key) throws IOException;
    void delete(String key) throws IOException;
}
