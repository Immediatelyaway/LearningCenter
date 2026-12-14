package io.lingua.embedded;

import com.fasterxml.jackson.databind.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

record WhisperCli(Path executable, Path model, ObjectMapper json) implements io.lingua.workspace.ai.LocalTranscriber {
    public JsonNode transcribe(Path audio, String language, Duration timeout, Runnable checkCancelled)
            throws IOException, InterruptedException {
        Path output = Path.of(audio + ".json");
        Process process = new ProcessBuilder(executable.toString(), "-m", model.toString(), "-ng", "-t", "4",
            "-l", language.isBlank() ? "auto" : language, "-oj", "-of", audio.toString(), "-f", audio.toString())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                checkCancelled.run();
                if (System.nanoTime() > deadline) throw new IOException("Whisper timeout");
            }
            if (process.exitValue()!=0 || Files.size(output)>2_000_000) throw new IOException("Whisper failed");
            var result = json.createObjectNode();
            var segments = result.putArray("segments");
            for (var row : json.readTree(output.toFile()).required("transcription")) {
                var offsets = row.required("offsets");
                segments.addObject().put("start",offsets.required("from").asLong()/1000.0)
                    .put("end",offsets.required("to").asLong()/1000.0).put("text",row.required("text").asText());
            }
            return result;
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
            Files.deleteIfExists(output);
        }
    }
}
