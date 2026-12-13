package io.lingua.workspace.ai;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

public interface RecognitionEngine {
    record Request(String nativeLanguage, String learningLanguage, Mode mode,
                   String asrModelId, String ocrModelId, String translationModelId,
                   long startMs, Long endMs, String outputPolicy, Map<String, String> options) {}
    enum Mode { ASR, OCR, ASR_OCR }

    record Context(String taskId, Path authorizedMedia, long startMs, long endMs,
                   Runnable checkCancelled, JsonNode modelSnapshot) {}
    record Segment(String id, long startMs, long endMs, String learningText, String nativeText,
                   List<String> sources, boolean confirmed, long revision) {}
    record RawSegment(String id, long startMs, long endMs, String text, String source, JsonNode evidence) {}

    interface Sink {
        void stage(String stage);
        void segment(Segment segment, long processedMs, int confirmedCount);
    }
    interface AsrAdapter {
        List<RawSegment> transcribe(Request request, Context context, Sink sink) throws Exception;
    }
    interface OcrAdapter {
        List<RawSegment> extract(Request request, Context context, Sink sink) throws Exception;
    }
    interface FusionService {
        List<RawSegment> fuse(List<RawSegment> speech, List<RawSegment> visual);
    }
    interface TranslationAdapter {
        List<Segment> translate(Request request, List<RawSegment> segments, Context context, Sink sink) throws Exception;
    }

    void recognize(Request request, Context context, Sink sink) throws Exception;
}
