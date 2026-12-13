package io.lingua.workspace.ai;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
class TestRecognitionEngine implements RecognitionEngine {
    private static final Map<String, List<String>> FIXTURES = Map.of(
            "en", List.of("Let's take a closer look.", "The results are significant.", "Practice makes progress."),
            "zh", List.of("让我们仔细看一看。", "这些结果很显著。", "练习带来进步。"),
            "ja", List.of("詳しく見てみましょう。", "結果は重要です。", "練習すれば上達します。"),
            "es", List.of("Veamos esto más de cerca.", "Los resultados son significativos.", "La práctica nos ayuda a progresar."),
            "fr", List.of("Regardons de plus près.", "Les résultats sont significatifs.", "La pratique fait progresser."),
            "de", List.of("Schauen wir genauer hin.", "Die Ergebnisse sind bedeutsam.", "Übung bringt Fortschritt."));

    @Override
    public void recognize(Request request, Context context, Sink sink) throws InterruptedException {
        List<String> sources = switch (request.mode()) {
            case ASR -> List.of("ASR");
            case OCR -> List.of("OCR");
            case ASR_OCR -> List.of("ASR", "OCR");
        };
        for (String stage : sources) {
            sink.stage(stage);
            pause(context);
        }
        if (request.mode() == Mode.ASR_OCR) {
            sink.stage("FUSION");
            pause(context);
        }
        sink.stage("TRANSLATION");
        long total = context.endMs() - context.startMs();
        int count = (int) Math.min(3, total);
        for (int index = 0; index < count; index++) {
            long start = context.startMs() + index * total / count;
            long end = context.startMs() + (index + 1) * total / count;
            String id = "test-" + (index + 1);
            String origin = fixture(request.learningLanguage(), index);
            String translation = fixture(request.nativeLanguage(), index);
            sink.segment(new Segment(id, start, end, origin, "", sources, false, 1), start - context.startMs(), index);
            pause(context);
            sink.segment(new Segment(id, start, end, origin, translation, sources, true, 2),
                    end - context.startMs(), index + 1);
            pause(context);
        }
    }

    private static String fixture(String language, int index) {
        String base = Locale.forLanguageTag(language).getLanguage();
        return FIXTURES.containsKey(base) ? FIXTURES.get(base).get(index) : "[" + language + "] TEST " + (index + 1);
    }

    private static void pause(Context context) throws InterruptedException {
        context.checkCancelled().run();
        Thread.sleep(350);
        context.checkCancelled().run();
    }
}
