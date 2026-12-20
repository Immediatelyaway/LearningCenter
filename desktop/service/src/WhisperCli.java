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
        // Windows whisper-cli can fail to open a model under a non-ASCII installation path.
        Path absoluteModel=model.toAbsolutePath();
        Process process = new ProcessBuilder(executable.toAbsolutePath().toString(), "-m", absoluteModel.getFileName().toString(), "-ng", "-t", "4",
            "-l", language.isBlank() ? "auto" : language, "-oj", "-ojf", "-of", audio.toString(), "-f", audio.toString())
            .directory(absoluteModel.getParent().toFile())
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
                var segment=segments.addObject().put("start",offsets.required("from").asLong()/1000.0)
                    .put("end",offsets.required("to").asLong()/1000.0).put("text",row.required("text").asText());
                // Mean probability of spoken tokens, for relative review priority only.
                int count=0;
                double sum=0;
                for (var token:row.path("tokens")) {
                    String text=token.path("text").asText("").strip();
                    double probability=token.path("p").asDouble(-1);
                    if (text.isEmpty() || text.startsWith("[_") || text.startsWith("<|")
                            || !(probability>=0 && probability<=1)) continue;
                    sum+=probability;
                    count++;
                }
                if(count>0)segment.put("tokenMean",sum/count);
            }
            return result;
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor();
            Files.deleteIfExists(output);
        }
    }
}
