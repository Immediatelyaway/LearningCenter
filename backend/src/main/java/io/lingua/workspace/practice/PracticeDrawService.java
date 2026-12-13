package io.lingua.workspace.practice;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.lingua.workspace.common.ApiException;
import io.lingua.workspace.learning.VideoVocabularyService;
import io.lingua.workspace.library.LibraryService;
import io.lingua.workspace.review.FavoriteLineService;
import io.lingua.workspace.vocabulary.DictionaryService;
import io.lingua.workspace.vocabulary.WordbookService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class PracticeDrawService {
    private static final Set<String> SOURCES = Set.of("DICTIONARY", "VIDEO_WORDS", "FAVORITE_WORDS", "FAVORITE_LINES");
    private static final Set<String> MODES = Set.of("en-zh", "zh-en", "fill", "self");
    private static final java.util.regex.Pattern HAN = java.util.regex.Pattern.compile("\\p{IsHan}");
    private static final java.util.regex.Pattern WORDS = java.util.regex.Pattern.compile("\\p{L}+(?:['’]\\p{L}+)*");
    private static final int PAGE_SIZE = 100;

    public record Settings(List<String> sources, List<String> videoIds, List<String> topicCodes,
                           List<String> levelCodes, boolean favoritesOnly, List<String> modes, Map<String, Integer> quotas) {}
    public record Draw(@NotBlank @Size(max = 100) String title,
                       @NotNull @Pattern(regexp = "IMMEDIATE|AFTER_SUBMIT") String judgeMode,
                       @Min(1) @Max(100) int requested, @NotNull @Valid Settings settings) {}
    private record Origin(String videoId, String videoTitle, Long startMs, String trackId) {}
    private record Card(String id, String kind, String english, String chinese, List<String> alternateEnglish, Origin origin) {}
    private record Question(String id, String mode, Card item, String prompt, String hint, List<String> options, String answer) {}
    private record Video(String id, String title) {}

    private final ObjectMapper json;
    private final PracticeRoundService rounds;
    private final DictionaryService dictionary;
    private final WordbookService words;
    private final FavoriteLineService lines;
    private final VideoVocabularyService videoWords;
    private final LibraryService library;

    public PracticeDrawService(ObjectMapper json, PracticeRoundService rounds, DictionaryService dictionary, WordbookService words,
                               FavoriteLineService lines, VideoVocabularyService videoWords, LibraryService library) {
        this.json = json;
        this.rounds = rounds;
        this.dictionary = dictionary;
        this.words = words;
        this.lines = lines;
        this.videoWords = videoWords;
        this.library = library;
    }

    public PracticeRoundController.Round draw(long user, Draw input) {
        return rounds.create(user, prepare(user, input));
    }

    public PracticeRoundController.Create prepare(long user, Draw input) {
        var settings = input.settings();
        if (settings == null || input.requested() < 1 || input.requested() > 100
                || !validSelection(settings.sources(), SOURCES) || !validSelection(settings.modes(), MODES)
                || !validCodes(settings.topicCodes()) || !validCodes(settings.levelCodes())
                || settings.videoIds() == null || settings.videoIds().size() > 300
                || settings.videoIds().stream().anyMatch(id -> id == null || !id.matches("[1-9][0-9]{0,17}"))) {
            throw invalid("请选择有效的题目来源、题型和筛选条件。");
        }
        if (settings.quotas() != null && (settings.quotas().entrySet().stream().anyMatch(entry ->
                !MODES.contains(entry.getKey()) || entry.getValue() != null && entry.getValue() > 0 && !settings.modes().contains(entry.getKey()) || entry.getValue() == null || entry.getValue() < 0 || entry.getValue() > 100)
                || settings.quotas().values().stream().mapToInt(Integer::intValue).sum() != input.requested())) {
            throw invalid("每种题型的题量总和应与请求的题数一致。");
        }
        var cards = new ArrayList<Card>();
        if (settings.sources().contains("VIDEO_WORDS")) addVideoWords(user, settings, cards);
        if (settings.sources().contains("FAVORITE_WORDS")) addFavoriteWords(user, settings, cards);
        if (settings.sources().contains("FAVORITE_LINES")) addFavoriteLines(user, settings, cards);
        if (settings.sources().contains("DICTIONARY")) {
            dictionary.practiceSample(settings.topicCodes(), settings.levelCodes(), Math.max(60, input.requested() * 3))
                    .forEach(word -> cards.add(new Card("dictionary:" + word.id(), "word", word.lemma(), word.definition(), List.of(), null)));
        }
        var questions = questions(cards, settings, input.requested());
        if (questions.isEmpty()) throw invalid("当前范围没有符合题型且有中文释义或译文的材料。请调整题目来源、筛选条件或题型。");
        return new PracticeRoundController.Create(input.title(), input.judgeMode(), input.requested(),
                json.valueToTree(settings), json.valueToTree(questions));
    }

    private void addVideoWords(long user, Settings settings, List<Card> cards) {
        Set<String> favorites = settings.favoritesOnly()
                ? words.highlights(user).entrySet().stream().filter(entry -> english(entry.getKey()))
                        .flatMap(entry -> entry.getValue().stream()).map(PracticeDrawService::normalize)
                        .collect(java.util.stream.Collectors.toSet()) : Set.of();
        for (var video : videos(user, settings.videoIds())) {
            var deck = videoWords.practiceWords(user, Long.parseLong(video.id()));
            for (var word : deck.words()) {
                if (matches(word.tagCodes(), settings) && (!settings.favoritesOnly() || favorites.contains(normalize(word.lemma())))) {
                    cards.add(new Card("video-word:" + video.id() + ":" + word.lemma(), "word", word.lemma(), word.definitionNative(),
                            List.of(), new Origin(video.id(), video.title(), word.startMs(), deck.trackId())));
                }
            }
        }
    }

    private List<Video> videos(long user, List<String> ids) {
        if (!ids.isEmpty()) return ids.stream().distinct().map(id -> {
            var video = library.requireVideo(user, Long.parseLong(id));
            return new Video(id, String.valueOf(video.get("title")));
        }).toList();
        var videos = new ArrayList<Video>();
        for (int page = 1; ; page++) {
            var result = library.search(user, new LibraryService.Search(null, null, null, null, null, null,
                    "READY", null, null, null, null, null, null, null, "name_asc", page, PAGE_SIZE));
            for (var row : json.valueToTree(result).path("items")) {
                videos.add(new Video(row.path("id").asText(), row.path("title").asText()));
            }
            if (page * (long) PAGE_SIZE >= ((Number) result.get("total")).longValue()) return videos;
        }
    }

    private void addFavoriteWords(long user, Settings settings, List<Card> cards) {
        var filters = new WordbookService.Filters(null, null, null, null, null, null, null);
        for (int page = 1; ; page++) {
            var batch = words.list(user, filters, page, PAGE_SIZE);
            for (var word : batch.items()) {
                if (!english(word.language())) continue;
                var entry = word.entry();
                var tags = entry == null ? List.<String>of() : entry.categories().stream().map(DictionaryService.Category::code).toList();
                if (!matches(tags, settings)) continue;
                var context = word.contexts().stream().filter(item -> item.videoId() != null &&
                        (settings.videoIds().isEmpty() || settings.videoIds().contains(item.videoId()))).findFirst().orElse(null);
                if (context == null && !settings.videoIds().isEmpty()) continue;
                var meaning = entry == null ? word.customDefinition() : entry.senses().stream().map(DictionaryService.Sense::definitionNative)
                        .filter(PracticeDrawService::hasChinese).findFirst().orElse(word.customDefinition());
                var origin = context == null ? null : new Origin(context.videoId(), context.videoTitle(), context.startMs(), context.trackId());
                cards.add(new Card("favorite-word:" + word.id(), "word", word.lemma(), meaning,
                        entry == null ? List.of() : entry.spellings(), origin));
            }
            if (batch.items().isEmpty() || page * (long) PAGE_SIZE >= batch.total()) return;
        }
    }

    private void addFavoriteLines(long user, Settings settings, List<Card> cards) {
        for (int page = 1; ; page++) {
            var batch = lines.list(user, null, page, PAGE_SIZE);
            for (var line : batch.items()) {
                var sentence = line.snapshot();
                if (!english(sentence.language()) || (!settings.videoIds().isEmpty() &&
                        (sentence.videoId() == null || !settings.videoIds().contains(sentence.videoId())))) continue;
                var origin = line.videoAvailable() ? new Origin(sentence.videoId(), sentence.videoTitle(), sentence.startMs(), sentence.trackId()) : null;
                cards.add(new Card("favorite-line:" + line.id(), "sentence", sentence.learningText(), sentence.nativeText(), List.of(), origin));
            }
            if (batch.items().isEmpty() || page * (long) PAGE_SIZE >= batch.total()) return;
        }
    }

    private static List<Question> questions(List<Card> cards, Settings settings, int requested) {
        var unique = new LinkedHashMap<String, Card>();
        for (var card : cards) {
            if (card.english() != null && !card.english().isBlank() && hasChinese(card.chinese())) {
                unique.putIfAbsent(card.kind() + ":" + normalize(card.english()), card);
            }
        }
        var deck = new ArrayList<>(unique.values());
        Collections.shuffle(deck);
        var result = new ArrayList<Question>();
        var seenPrompts = new HashSet<String>();
        var drawn = new LinkedHashMap<String, Integer>();
        int nextMode = 0;
        for (Card card : deck) {
            if (result.size() == requested) break;
            for (int offset = 0; offset < settings.modes().size(); offset++) {
                int index = (nextMode + offset) % settings.modes().size();
                String mode = settings.modes().get(index);
                if (settings.quotas() != null && drawn.getOrDefault(mode, 0) >= settings.quotas().getOrDefault(mode, 0)) continue;
                boolean englishPrompt = "en-zh".equals(mode) || "self".equals(mode);
                String prompt = (englishPrompt ? card.english() : card.chinese()).strip();
                String answer = (englishPrompt ? card.chinese() : card.english()).strip();
                if (seenPrompts.contains(normalize(prompt))) continue;
                String hint = "fill".equals(mode) ? WORDS.matcher(answer).replaceAll(match ->
                        match.group().substring(0, 1) + match.group().substring(1).replaceAll("\\p{L}", "_")) : null;
                if (Objects.equals(hint, answer)) continue;
                var options = switch (mode) {
                    case "en-zh", "zh-en" -> options(deck, card, answer, englishPrompt);
                    default -> List.<String>of();
                };
                if (options.isEmpty() && ("en-zh".equals(mode) || "zh-en".equals(mode))) continue;
                result.add(new Question(mode + ":" + card.id(), mode, card, prompt, hint, options, answer));
                seenPrompts.add(normalize(prompt));
                drawn.merge(mode, 1, Integer::sum);
                nextMode = (index + 1) % settings.modes().size();
                break;
            }
        }
        return result;
    }

    private static List<String> options(List<Card> deck, Card card, String answer, boolean englishPrompt) {
        var options = new ArrayList<>(List.of(answer));
        var seen = new HashSet<>(Set.of(normalize(answer)));
        if (!englishPrompt) card.alternateEnglish().forEach(spelling -> seen.add(normalize(spelling)));
        int start = java.util.concurrent.ThreadLocalRandom.current().nextInt(deck.size());
        for (int offset = 0; offset < deck.size() && options.size() < 4; offset++) {
            var candidate = deck.get((start + offset) % deck.size());
            if (!candidate.kind().equals(card.kind()) || normalize(candidate.english()).equals(normalize(card.english()))
                    || normalize(candidate.chinese()).equals(normalize(card.chinese()))) continue;
            if (!englishPrompt && candidate.alternateEnglish().stream().anyMatch(spelling -> seen.contains(normalize(spelling)))) continue;
            String option = (englishPrompt ? candidate.chinese() : candidate.english()).strip();
            if (seen.add(normalize(option))) {
                options.add(option);
                if (!englishPrompt) candidate.alternateEnglish().forEach(spelling -> seen.add(normalize(spelling)));
            }
        }
        if (options.size() < 2) return List.of();
        Collections.shuffle(options);
        return options;
    }

    private static boolean validSelection(List<String> values, Set<String> allowed) {
        return values != null && !values.isEmpty() && values.size() <= allowed.size()
                && values.stream().allMatch(value -> value != null && allowed.contains(value))
                && values.stream().distinct().count() == values.size();
    }

    private static boolean validCodes(List<String> codes) {
        return codes != null && codes.size() <= 100 && codes.stream().allMatch(code -> code != null && code.matches("[A-Z0-9_:-]{1,80}"));
    }

    private static boolean matches(List<String> tags, Settings settings) {
        return (settings.topicCodes().isEmpty() || settings.topicCodes().stream().anyMatch(tags::contains))
                && (settings.levelCodes().isEmpty() || settings.levelCodes().stream().anyMatch(tags::contains));
    }

    private static boolean english(String language) {
        return language != null && (language.equalsIgnoreCase("en") || language.toLowerCase(Locale.ROOT).startsWith("en-"));
    }

    private static boolean hasChinese(String text) { return text != null && HAN.matcher(text).find(); }

    private static String normalize(String text) {
        return Normalizer.normalize(text.strip(), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replace('’', '\'');
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest("PRACTICE_DRAW_INVALID", message);
    }
}
