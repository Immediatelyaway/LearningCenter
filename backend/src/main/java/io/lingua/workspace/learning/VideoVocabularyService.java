package io.lingua.workspace.learning;

import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.corpus.CorpusTokenizer;
import io.lingua.workspace.vocabulary.DictionaryService;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VideoVocabularyService {
    private static final int MASTERY_BATCH_SIZE = 500;
    private static final int PREVIEW_LIMIT = 12;

    public enum Status { READY, NO_READY_TRACK, UNSUPPORTED_LANGUAGE }
    public enum Mastery { MASTERED, LEARNING, UNLEARNED, UNASSESSED }
    public enum TagKind { TOPIC, LEVEL }
    public record Word(String lemma, long occurrences, long startMs, Mastery mastery) {}
    public record Analysis(Status status, String trackId, String trackTitle, String language, long totalTokens,
                           int uniqueWords, Map<Mastery, Long> tokenCounts, List<Word> preview) {}
    public record Usage(String lemma, long occurrences, long startMs, List<String> tagCodes) {}
    public record Tag(String code, String name, String groupName, TagKind kind, long words) {}
    public record Distribution(Status status, String trackId, String trackTitle, String language, long totalTokens,
                               int uniqueWords, List<Usage> words, List<Tag> tags) {}
    public record PracticeWord(String lemma, long startMs, List<String> tagCodes, String definitionNative) {}
    public record PracticeWords(String trackId, List<PracticeWord> words) {}

    private record Track(String id, String title, String language) {}
    private record Frequency(long occurrences, long firstStartMs) {
        Frequency merge(Frequency other) {
            return new Frequency(occurrences + other.occurrences, Math.min(firstStartMs, other.firstStartMs));
        }
    }

    private final JdbcClient jdbc;
    private final DictionaryService dictionary;
    private final CorpusTokenizer tokenizer = new CorpusTokenizer();

    public VideoVocabularyService(JdbcClient jdbc, DictionaryService dictionary) {
        this.jdbc = jdbc;
        this.dictionary = dictionary;
    }

    @Transactional(readOnly = true)
    public Analysis analyze(long userId, long videoId) {
        var track = track(userId, videoId);
        if (track.id() == null) return empty(Status.NO_READY_TRACK, track);

        String baseLanguage = Locale.forLanguageTag(track.language()).getLanguage();
        if (!baseLanguage.equals("en")) return empty(Status.UNSUPPORTED_LANGUAGE, track);

        var words = countWords(track, baseLanguage);

        var mastery = loadMastery(userId, track.language(), baseLanguage, List.copyOf(words.keySet()));
        var counts = emptyCounts();
        var preview = words.entrySet().stream().map(entry -> {
            String lemma = entry.getKey();
            Frequency frequency = entry.getValue();
            Mastery status = mastery.getOrDefault(lemma, Mastery.UNASSESSED);
            return new Word(lemma, frequency.occurrences(), frequency.firstStartMs(), status);
        }).toList();
        long total = 0;
        for (var word : preview) {
            counts.merge(word.mastery(), word.occurrences(), Long::sum);
            total += word.occurrences();
        }
        var upcoming = preview.stream().filter(word -> word.mastery() != Mastery.MASTERED)
                .sorted(Comparator.comparingLong(Word::occurrences).reversed().thenComparing(Word::lemma))
                .limit(PREVIEW_LIMIT).toList();
        return new Analysis(Status.READY, track.id(), track.title(), track.language(), total, words.size(), counts, upcoming);
    }

    @Transactional(readOnly = true)
    public Distribution distribution(long userId, long videoId) {
        var track = track(userId, videoId);
        if (track.id() == null) return new Distribution(Status.NO_READY_TRACK, null, null, null, 0, 0, List.of(), List.of());
        String baseLanguage = Locale.forLanguageTag(track.language()).getLanguage();
        if (!baseLanguage.equals("en")) {
            return new Distribution(Status.UNSUPPORTED_LANGUAGE, track.id(), track.title(), track.language(), 0, 0, List.of(), List.of());
        }

        var words = countWords(track, baseLanguage);
        var categories = dictionary.categoriesForLemmas(words.keySet(), baseLanguage);
        var tagCounts = new HashMap<DictionaryService.Category, Long>();
        var tagOccurrences = new HashMap<DictionaryService.Category, Long>();
        var usages = words.entrySet().stream().map(entry -> {
            var tags = categories.getOrDefault(entry.getKey(), List.of());
            var frequency = entry.getValue();
            for (var tag : tags) {
                tagCounts.merge(tag, 1L, Long::sum);
                tagOccurrences.merge(tag, frequency.occurrences(), Long::sum);
            }
            return new Usage(entry.getKey(), frequency.occurrences(), frequency.firstStartMs(),
                    tags.stream().map(DictionaryService.Category::code).toList());
        }).sorted(Comparator.comparingLong(Usage::occurrences).reversed().thenComparing(Usage::lemma)).toList();
        var tags = tagCounts.keySet().stream()
                .sorted(Comparator.comparingLong((DictionaryService.Category tag) -> tagOccurrences.get(tag)).reversed()
                        .thenComparing(DictionaryService.Category::code))
                .map(tag -> new Tag(tag.code(), tag.name(), tag.groupName(),
                        isTopic(tag.code()) ? TagKind.TOPIC : TagKind.LEVEL, tagCounts.get(tag)))
                .toList();
        long total = usages.stream().mapToLong(Usage::occurrences).sum();
        return new Distribution(Status.READY, track.id(), track.title(), track.language(), total, words.size(), usages, tags);
    }

    @Transactional(readOnly = true)
    public PracticeWords practiceWords(long userId, long videoId) {
        var track = track(userId, videoId);
        if (track.id() == null || !"en".equals(Locale.forLanguageTag(track.language()).getLanguage())) {
            return new PracticeWords(track.id(), List.of());
        }
        var words = countWords(track, "en");
        var definitions = dictionary.chineseDefinitionsForLemmas(words.keySet(), "en");
        var categories = dictionary.categoriesForLemmas(definitions.keySet(), "en");
        var material = definitions.entrySet().stream().filter(entry -> words.containsKey(entry.getKey())).map(entry -> {
            String lemma = entry.getKey();
            var tags = categories.getOrDefault(lemma, List.of()).stream().map(DictionaryService.Category::code).toList();
            return new PracticeWord(lemma, words.get(lemma).firstStartMs(), tags, entry.getValue());
        }).toList();
        return new PracticeWords(track.id(), material);
    }

    private Track track(long userId, long videoId) {
        return jdbc.sql("""
                SELECT t.id,t.title,t.learning_language
                FROM video v
                LEFT JOIN subtitle_track t ON t.id=v.corpus_track_id AND t.video_id=v.id
                    AND t.user_id=v.user_id AND t.status='READY'
                WHERE v.id=:video AND v.user_id=:user AND v.deleted_at IS NULL
                """).param("video", videoId).param("user", userId)
                .query((rs, row) -> new Track(rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional().orElseThrow(ApiException::notFound);
    }

    private Map<String, Frequency> countWords(Track track, String baseLanguage) {
        var forms = countForms(Long.parseLong(track.id()));
        var candidates = dictionary.corpusLemmaCandidates(forms.keySet(), baseLanguage);
        var words = new HashMap<String, Frequency>();
        forms.forEach((form, frequency) -> {
            var matches = candidates.getOrDefault(form, List.of());
            String lemma = matches.size() == 1 ? matches.getFirst() : form;
            words.merge(lemma, frequency, Frequency::merge);
        });
        return words;
    }

    private static boolean isTopic(String code) {
        return code.startsWith("TOPIC_") || code.startsWith("DOMAIN_") || code.startsWith("PHRASE_");
    }

    private Map<String, Frequency> countForms(long track) {
        var forms = new HashMap<String, Frequency>();
        jdbc.sql("""
                SELECT start_ms,learning_text FROM subtitle_segment
                WHERE track_id=:track AND status='final'
                """).param("track", track).query((RowCallbackHandler) rs -> {
                    long start = rs.getLong(1);
                    for (var token : tokenizer.split(rs.getString(2))) {
                        String form = token.form();
                        if (form.length() <= 200 && form.codePoints().anyMatch(Character::isLetter)) {
                            forms.merge(form, new Frequency(1, start), Frequency::merge);
                        }
                    }
                });
        return forms;
    }

    private Map<String, Mastery> loadMastery(long user, String trackLanguage, String baseLanguage, List<String> words) {
        var mastery = new HashMap<String, Mastery>();
        for (int start = 0; start < words.size(); start += MASTERY_BATCH_SIZE) {
            var batch = words.subList(start, Math.min(words.size(), start + MASTERY_BATCH_SIZE));
            jdbc.sql("""
                    SELECT normalized_lemma,mastery_status FROM user_word
                    WHERE user_id=:user AND unfavorited_at IS NULL AND language IN (:base,:language) AND normalized_lemma IN (:batch)
                    ORDER BY (language=:language)
                    """).param("user", user).param("base", baseLanguage).param("language", trackLanguage).param("batch", batch)
                    .query((RowCallbackHandler) rs -> mastery.put(rs.getString(1), Mastery.valueOf(rs.getString(2))));
        }
        return mastery;
    }

    private Analysis empty(Status status, Track track) {
        return new Analysis(status, track.id(), track.title(), track.language(), 0, 0, emptyCounts(), List.of());
    }

    private EnumMap<Mastery, Long> emptyCounts() {
        var counts = new EnumMap<Mastery, Long>(Mastery.class);
        for (Mastery mastery : Mastery.values()) counts.put(mastery, 0L);
        return counts;
    }
}
