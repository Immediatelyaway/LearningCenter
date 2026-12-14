package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;

public interface LocalTranscriber {
    JsonNode transcribe(Path audio, String language, Duration timeout, Runnable checkCancelled)
            throws IOException, InterruptedException;
}
