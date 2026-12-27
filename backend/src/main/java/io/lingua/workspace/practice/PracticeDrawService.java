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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class PracticeDrawService {
    private static final Set<String> SOURCES = Set.of("WORDS", "PHRASES", "LINES", "DICTIONARY", "VIDEO_WORDS", "FAVORITE_WORDS", "FAVORITE_LINES", "VIDEO_LINES");
    static final Set<String> MODES = Set.of("en-zh", "zh-en", "fill", "self", "listen-word", "listen-line");
    private static final String WORD_PROMPT = "听发音，写出单词";
    private static final String LINE_PROMPT = "听原声，写出英文台词";
    private static final java.util.regex.Pattern HAN = java.util.regex.Pattern.compile("\\p{IsHan}");
    private static final java.util.regex.Pattern WORDS = java.util.regex.Pattern.compile("\\p{L}+(?:['’]\\p{L}+)*");
    private static final int PAGE_SIZE = 100;

    public record Settings(List<String> sources, List<String> videoIds, List<String> topicCodes,
                           List<String> levelCodes, boolean favoritesOnly, List<String> modes, Map<String, Integer> quotas,
                           boolean includeLocalMedia) {}
    public record Draw(@NotBlank @Size(max = 100) String title,
                       @NotNull @Pattern(regexp = "IMMEDIATE|AFTER_SUBMIT") String judgeMode,
                       @Min(1) @Max(5000) int requested, @NotNull @Valid Settings settings) {}
    private record Origin(String videoId, String videoTitle, Long startMs, String trackId, Long endMs,
                          String learningText, String nativeText) {
        Origin(String videoId, String videoTitle, Long startMs, String trackId, Long endMs) {
            this(videoId,videoTitle,startMs,trackId,endMs,null,null);
        }
    }
    private record Card(String id, String kind, String english, String chinese, List<String> alternateEnglish, Origin origin,
                        String audioUs, String audioUk, boolean listeningOnly) {
        Card(String id, String kind, String english, String chinese, List<String> alternateEnglish, Origin origin) {
            this(id, kind, english, chinese, alternateEnglish, origin, null, null, false);
        }

        boolean wordAudio() {
            return kind.equals("word") && WORD_AUDIO.matcher(english.strip()).matches();
        }

        boolean lineAudio() {
            return kind.equals("sentence") && origin != null && origin.startMs() != null && origin.endMs() != null
                    && origin.startMs() >= 0 && origin.endMs() - origin.startMs() >= 350 && origin.endMs() - origin.startMs() <= 30_000
                    && english.length() <= 450 && english.matches("(?s).*[A-Za-z].*")
                    && !english.strip().matches("(?s)^[\\[（(【].*[\\]）)】]$");
        }
    }
    private record Question(String id, String mode, Card item, String prompt, String hint, List<String> options, String answer) {}
    private record Video(String id, String title) {}

    private final ObjectMapper json;
    private final PracticeRoundService rounds;
    private final DictionaryService dictionary;
    private final WordbookService words;
    private final FavoriteLineService lines;
    private final VideoVocabularyService videoWords;
    private final LibraryService library;
    private final JdbcClient jdbc;

    public PracticeDrawService(ObjectMapper json, PracticeRoundService rounds, DictionaryService dictionary, WordbookService words,
                               FavoriteLineService lines, VideoVocabularyService videoWords, LibraryService library, JdbcClient jdbc) {
        this.json = json;
        this.rounds = rounds;
        this.dictionary = dictionary;
        this.words = words;
        this.lines = lines;
        this.videoWords = videoWords;
        this.library = library;
        this.jdbc = jdbc;
    }

    public PracticeRoundController.Round draw(long user, Draw input) {
        return rounds.create(user, prepare(user, input));
    }

    private static final Set<String> MATERIALS = Set.of("WORDS","PHRASES","LINES");
    private static final java.util.regex.Pattern WORD_AUDIO = java.util.regex.Pattern.compile("[A-Za-z]+(?:['’ -][A-Za-z]+)*");
    private static final java.util.regex.Pattern SPACE = java.util.regex.Pattern.compile("\\s+");
    private static final java.util.regex.Pattern TRAILING = java.util.regex.Pattern.compile("[.!?。！？]+$");
    private static final java.util.regex.Pattern FILLABLE = java.util.regex.Pattern.compile("\\p{L}\\p{L}");
    public record Availability(int total, int maximum) {}

    public Availability available(long user, Settings settings) {
        validate(settings);
        var pool = pool(user,settings);
        int total = pool.cards().size();
        return new Availability(total, Math.min(5000,total));
    }

    private record Pool(List<Card> cards, Map<String,List<Card>> choices) {}

    private static String material(Card c) {
        return c.kind().equals("sentence") ? "LINES" : c.english().strip().contains(" ") ? "PHRASES" : "WORDS";
    }

    private Pool pool(long user, Settings settings) {
        if (!MATERIALS.containsAll(settings.sources()) || settings.quotas()!=null) {
            throw invalid("请选择有效的题目来源和题型。");
        }
        boolean word = settings.sources().contains("WORDS");
        boolean phrase = settings.sources().contains("PHRASES");
        boolean lines = settings.sources().contains("LINES");
        var modes = settings.modes();
        var cards = new ArrayList<Card>();
        if ((word || phrase) && modes.stream().anyMatch(m -> !m.equals("listen-line"))) {
            if (settings.favoritesOnly()) addFavoriteWords(user,settings,cards);
            if (!settings.videoIds().isEmpty()) {
                if (word) addVideoWords(user,settings,cards);
                if (phrase) addVideoPhrases(user,settings,cards);
            } else if (!settings.favoritesOnly()) {
                for (var entry : dictionary.practicePool(settings.topicCodes(),settings.levelCodes(),0,word,phrase)) {
                    cards.add(new Card("dictionary:"+entry.id(),"word",entry.lemma(),entry.definition(),
                            List.of(),null,entry.audioUs(),entry.audioUk(),false));
                }
            }
        }
        if (lines && modes.stream().anyMatch(m -> !m.equals("listen-word"))) {
            if (settings.favoritesOnly()) addFavoriteLines(user,settings,cards);
            else {
                if (modes.stream().anyMatch(m -> !m.startsWith("listen-"))) cards.addAll(sampleVideoLines(user,settings,0,false));
                if (modes.contains("listen-line")) cards.addAll(sampleVideoLines(user,settings,0,true));
            }
        }
        var unique = new LinkedHashMap<String,Card>();
        for (var c : cards) {
            if (c.english()==null || c.english().isBlank() || !settings.sources().contains(material(c))) continue;
            String key = TRAILING.matcher(SPACE.matcher(normalize(c.english())).replaceAll(" ")).replaceAll("").strip();
            if (key.isEmpty()) continue;
            unique.merge(key,c,(a,b)->{
                var best = hasChinese(a.chinese()) || !hasChinese(b.chinese()) ? a : b;
                if (best.kind().equals("sentence") && !best.lineAudio() && (a.lineAudio() || b.lineAudio())) {
                    return new Card(best.id(),best.kind(),best.english(),best.chinese(),best.alternateEnglish(),
                            a.lineAudio() ? a.origin() : b.origin());
                }
                return best;
            });
        }
        var choices = new LinkedHashMap<String,List<Card>>();
        var meanings = new HashSet<String>();
        var first = new LinkedHashMap<String,String>();
        boolean needOptions = modes.stream().anyMatch(PracticeDrawService::choice);
        var variants = new HashSet<String>();
        if (needOptions) for (var c : unique.values()) {
            if (!hasChinese(c.chinese())) continue;
            choices.computeIfAbsent(c.kind(), k -> new ArrayList<>()).add(c);
            if (!c.alternateEnglish().isEmpty()) variants.add(c.kind());
            String text = normalize(c.chinese());
            String other = first.putIfAbsent(c.kind(), text);
            if (other!=null && !other.equals(text)) meanings.add(c.kind());
        }
        choices.keySet().retainAll(meanings);
        var usable = new ArrayList<Card>();
        for (var c : unique.values()) {
            for (String mode : modes) {
                if (!supports(c,mode) || (choice(mode) && !meanings.contains(c.kind()))) continue;
                if (mode.equals("zh-en") && variants.contains(c.kind())
                        && options(choices.get(c.kind()),c,c.english().strip(),false).isEmpty()) continue;
                usable.add(c);
                break;
            }
        }
        return new Pool(usable,choices);
    }

    private static boolean choice(String mode) {
        return mode.equals("en-zh") || mode.equals("zh-en");
    }

    private static boolean supports(Card c, String mode) {
        return switch (mode) {
            case "listen-word" -> c.wordAudio();
            case "listen-line" -> c.lineAudio();
            case "fill" -> hasChinese(c.chinese()) && FILLABLE.matcher(c.english()).find();
            default -> hasChinese(c.chinese());
        };
    }

    private PracticeRoundController.Create manual(long user, Draw input) {
        var settings = input.settings();
        var pool = pool(user,settings);
        if (input.requested()>pool.cards().size()) {
            throw invalid("当前条件下共可抽取 "+pool.cards().size()+" 题，请重新选择题量。");
        }
        // Rotate through source queues so a small selection is not swamped by the public dictionary.
        var queues = new LinkedHashMap<String,java.util.ArrayDeque<Card>>();
        for (var source : settings.sources()) queues.put(source,new java.util.ArrayDeque<>());
        Collections.shuffle(pool.cards());
        pool.choices().values().forEach(Collections::shuffle);
        for (var c : pool.cards()) queues.get(material(c)).add(c);
        var result = new ArrayList<Question>();
        var modes = new ArrayList<>(settings.modes());
        var used = new LinkedHashMap<String,Integer>();
        while (result.size()<input.requested()) {
            int before = result.size();
            for (var queue : queues.values()) {
                if (queue.isEmpty() || result.size()==input.requested()) continue;
                var card = queue.remove();
                modes.sort(java.util.Comparator.comparingInt(m -> used.getOrDefault(m,0)));
                for (String mode : modes) {
                    if (!supports(card,mode)) continue;
                    var question = makeQuestion(card,mode,pool.choices().getOrDefault(card.kind(),List.of()));
                    if (question==null) continue;
                    result.add(question);
                    used.merge(mode,1,Integer::sum);
                    break;
                }
            }
            if (result.size()==before) throw invalid("题目来源已变化，请重新选择题量。");
        }
        return new PracticeRoundController.Create(input.title(),input.judgeMode(),input.requested(),
                json.valueToTree(settings),json.valueToTree(result));
    }

    private static Question makeQuestion(Card card,String mode,List<Card> deck) {
        boolean englishPrompt = "en-zh".equals(mode) || "self".equals(mode);
        String prompt = switch (mode) {
            case "listen-word" -> card.english().contains(" ") ? "听发音，写出短语" : WORD_PROMPT;
            case "listen-line" -> LINE_PROMPT;
            default -> (englishPrompt ? card.english() : card.chinese()).strip();
        };
        String answer = (englishPrompt ? card.chinese() : card.english()).strip();
        String hint = "fill".equals(mode) ? WORDS.matcher(answer).replaceAll(match ->
                match.group().substring(0,1)+match.group().substring(1).replaceAll("\\p{L}", "_")) : null;
        if (Objects.equals(hint,answer)) return null;
        var options = choice(mode) ? options(deck,card,answer,englishPrompt) : List.<String>of();
        if (choice(mode) && options.isEmpty()) return null;
        return new Question(mode+":"+card.id(),mode,card,prompt,hint,options,answer);
    }

    private static void validate(Settings settings) {
        if (settings == null
                || !validSelection(settings.sources(), SOURCES) || !validSelection(settings.modes(), MODES)
                || !validCodes(settings.topicCodes()) || !validCodes(settings.levelCodes())
                || settings.videoIds() == null || settings.videoIds().size() > 300
                || settings.videoIds().stream().anyMatch(id -> id == null || !id.matches("[1-9][0-9]{0,17}"))) {
            throw invalid("请选择有效的题目来源、题型和筛选条件。");
        }
    }

    public PracticeRoundController.Create prepare(long user, Draw input) {
        var settings = input.settings();
        validate(settings);
        boolean manual = settings.sources().stream().anyMatch(MATERIALS::contains);
        if (input.requested()<1 || input.requested()>(manual ? 5000 : 100)) throw invalid("题目数量超出范围。");
        if (manual) return manual(user,input);
        if (settings.quotas() != null && (settings.quotas().entrySet().stream().anyMatch(entry ->
                !MODES.contains(entry.getKey()) || entry.getValue() != null && entry.getValue() > 0 && !settings.modes().contains(entry.getKey()) || entry.getValue() == null || entry.getValue() < 0 || entry.getValue() > 100)
                || settings.quotas().values().stream().mapToInt(Integer::intValue).sum() != input.requested())) {
            throw invalid("每种题型的题量总和应与请求的题数一致。");
        }
        var cards = new ArrayList<Card>();
        // Older saved rounds and agent requests may still combine multiple sources and modes.
        boolean needsWords = settings.modes().stream().anyMatch(mode -> !mode.equals("listen-line"));
        boolean needsLines = settings.modes().stream().anyMatch(mode -> !mode.equals("listen-word"));
        if (needsWords && settings.sources().contains("VIDEO_WORDS")) addVideoWords(user, settings, cards);
        if (needsWords && settings.sources().contains("FAVORITE_WORDS")) addFavoriteWords(user, settings, cards);
        if (needsLines && settings.sources().contains("FAVORITE_LINES")) addFavoriteLines(user, settings, cards);
        if (settings.sources().contains("VIDEO_LINES") && settings.modes().contains("listen-line")) {
            cards.addAll(sampleVideoLines(user, settings, Math.max(60, input.requested() * 5), true));
        }
        if (needsWords && settings.sources().contains("DICTIONARY")) {
            dictionary.practiceSample(settings.topicCodes(), settings.levelCodes(), Math.max(60, input.requested() * 3))
                    .forEach(word -> cards.add(new Card("dictionary:" + word.id(), "word", word.lemma(), word.definition(),
                            List.of(), null, word.audioUs(), word.audioUk(), false)));
        }
        return buildRound(input, cards);
    }

    private PracticeRoundController.Create buildRound(Draw input, List<Card> cards) {
        var settings = input.settings();
        var questions = questions(cards, settings, input.requested());
        if (questions.isEmpty()) {
            if (settings.modes().contains("listen-line")) {
                throw invalid("当前范围没有可听写的英文台词。请选择带英文字幕和原声的资源，或更换题目来源。");
            }
            if (!cards.isEmpty() && settings.modes().stream().allMatch(mode -> mode.equals("zh-en") || mode.equals("en-zh"))) {
                throw invalid("选择题至少需要两条释义不同的材料。请扩大抽题范围，或改用认识判断。");
            }
            throw invalid("当前范围没有符合所选题型的材料。请调整题目来源、筛选条件或题型。");
        }
        return new PracticeRoundController.Create(input.title(), input.judgeMode(), input.requested(),
                json.valueToTree(settings), json.valueToTree(questions));
    }

    private static final java.util.regex.Pattern ENGLISH_RUN = java.util.regex.Pattern.compile(
            "[a-z]+(?:['-][a-z]+)*(?:\\s+[a-z]+(?:['-][a-z]+)*)+");

    private void addVideoPhrases(long user, Settings settings, List<Card> cards) {
        // Resolve the user's selected subtitle tracks, and never combine text across captions or punctuation.
        var occurrences = new LinkedHashMap<String, Origin>();
        Set<String> dictionaryPhrases = settings.favoritesOnly() ? favoriteLemmas(user) : new HashSet<>(jdbc.sql("""
                SELECT normalized_lemma FROM dictionary_entry
                WHERE language='en' AND LOCATE(' ',normalized_lemma)>0
                """).query(String.class).list());
        int longest = dictionaryPhrases.stream().mapToInt(key -> 1 + (int) key.chars().filter(c -> c == ' ').count()).max().orElse(0);
        if (longest < 2) return;
        Map<String,List<String>> verbs = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT DISTINCT f.normalized_form,e.normalized_lemma FROM dictionary_form f
                JOIN dictionary_entry e ON e.id=f.entry_id WHERE e.language='en'
                  AND f.form_type IN ('p','d','i','3','past','participle','present',
                      '过去式','过去分词','现在分词','第三人称单数')
                """).query((org.springframework.jdbc.core.RowCallbackHandler) rs ->
                verbs.computeIfAbsent(rs.getString(1), key -> new ArrayList<>()).add(rs.getString(2)));
        jdbc.sql("""
                SELECT s.learning_text, s.start_ms, v.id AS video_id, v.title, t.id AS track_id
                FROM video v JOIN subtitle_track t ON t.id=v.corpus_track_id AND t.user_id=v.user_id AND t.video_id=v.id
                JOIN subtitle_segment s ON s.track_id=t.id AND s.status='final'
                WHERE v.user_id=:user AND v.id IN (:videos) AND v.deleted_at IS NULL AND t.status IN ('READY','PARTIAL')
                  AND (t.learning_language='en' OR t.learning_language LIKE 'en-%') ORDER BY s.start_ms
                """).param("user", user).param("videos", settings.videoIds().stream().map(Long::parseLong).toList())
                .query((org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    var origin = new Origin(rs.getString("video_id"), rs.getString("title"), rs.getLong("start_ms"),
                            rs.getString("track_id"), null);
                    var runs = ENGLISH_RUN.matcher(normalize(rs.getString("learning_text")));
                    while (runs.find()) {
                        String[] tokens = runs.group().split("\\s+");
                        for (int i = 0; i < tokens.length - 1; i++) {
                            String tail = "";
                            for (int j = i + 1; j < tokens.length && j - i < longest; j++) {
                                tail += " " + tokens[j];
                                String exact = tokens[i] + tail;
                                if (exact.length() > 200) break;
                                if (dictionaryPhrases.contains(exact)) occurrences.putIfAbsent(exact, origin);
                                else for (var base : verbs.getOrDefault(tokens[i], List.of())) {
                                    if (dictionaryPhrases.contains(base + tail)) occurrences.putIfAbsent(base + tail, origin);
                                }
                            }
                        }
                    }
                });
        var meanings = dictionary.chineseDefinitionsForLemmas(occurrences.keySet(), "en");
        var tags = dictionary.categoriesForLemmas(meanings.keySet(), "en");
        meanings.forEach((phrase, meaning) -> {
            var codes = tags.getOrDefault(phrase, List.of()).stream().map(DictionaryService.Category::code).toList();
            if (matches(codes, settings)) cards.add(new Card("video-phrase:" + phrase, "word", phrase, meaning,
                    List.of(), occurrences.get(phrase)));
        });
    }

    private Set<String> favoriteLemmas(long user) {
        return words.highlights(user).entrySet().stream().filter(entry -> english(entry.getKey()))
                .flatMap(entry -> entry.getValue().stream()).map(PracticeDrawService::normalize)
                .collect(java.util.stream.Collectors.toSet());
    }

    private void addVideoWords(long user, Settings settings, List<Card> cards) {
        Set<String> favorites = settings.favoritesOnly() ? favoriteLemmas(user) : Set.of();
        for (var video : videos(user, settings.videoIds())) {
            var deck = videoWords.practiceWords(user, Long.parseLong(video.id()));
            for (var word : deck.words()) {
                if (matches(word.tagCodes(), settings) && (!settings.favoritesOnly() || favorites.contains(normalize(word.lemma())))) {
                    cards.add(new Card("video-word:" + video.id() + ":" + word.lemma(), "word", word.lemma(), word.definitionNative(),
                            List.of(), new Origin(video.id(), video.title(), word.startMs(), deck.trackId(), null)));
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
                var origin = context == null ? null : new Origin(context.videoId(), context.videoTitle(), context.startMs(), context.trackId(), null,
                        context.learningText(), context.nativeText());
                cards.add(new Card("favorite-word:" + word.id(), "word", word.lemma(), Objects.requireNonNullElse(meaning, ""),
                        entry == null ? List.of() : entry.spellings(), origin,
                        entry == null ? null : entry.audioUs(), entry == null ? null : entry.audioUk(), false));
            }
            if (batch.items().isEmpty() || page * (long) PAGE_SIZE >= batch.total()) return;
        }
    }

    private void addFavoriteLines(long user, Settings settings, List<Card> cards) {
        var playable = new LinkedHashMap<String, Boolean>();
        for (int page = 1; ; page++) {
            var batch = lines.list(user, null, page, PAGE_SIZE);
            for (var line : batch.items()) {
                var sentence = line.snapshot();
                if (!english(sentence.language()) || (!settings.videoIds().isEmpty() &&
                        (sentence.videoId() == null || !settings.videoIds().contains(sentence.videoId())))) continue;
                boolean hasAudio = line.videoAvailable() && sentence.videoId() != null && settings.modes().contains("listen-line")
                        && playable.computeIfAbsent(sentence.videoId(), id -> canPlay(user, id, settings.includeLocalMedia()));
                var origin = line.videoAvailable() ? new Origin(sentence.videoId(), sentence.videoTitle(), sentence.startMs(),
                        sentence.trackId(), hasAudio ? sentence.endMs() : null) : null;
                cards.add(new Card("favorite-line:" + line.id(), "sentence", sentence.learningText(),
                        Objects.requireNonNullElse(sentence.nativeText(), ""), List.of(), origin));
            }
            if (batch.items().isEmpty() || page * (long) PAGE_SIZE >= batch.total()) return;
        }
    }

    private static final String PLAYABLE = """
            v.media_status='READY' AND v.deleted_at IS NULL AND (v.audio_channels IS NULL OR v.audio_channels>0) AND
            ((v.local_file_key IS NOT NULL AND :local) OR (v.local_file_key IS NULL AND
            EXISTS (SELECT 1 FROM media_asset m WHERE m.video_id=v.id AND m.user_id=v.user_id AND m.status='READY'
                AND (m.asset_type='PLAYBACK' OR (m.asset_type='ORIGINAL' AND m.mime_type='video/mp4')))))
            """;

    private boolean canPlay(long user, String id, boolean local) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM video v WHERE v.user_id=:user AND v.id=:id AND " + PLAYABLE + ")")
                .param("user", user).param("id", Long.parseLong(id)).param("local", local).query(Boolean.class).single();
    }

    private List<Card> sampleVideoLines(long user, Settings settings, int limit, boolean listening) {
        var parameters = new LinkedHashMap<String, Object>();
        parameters.put("user", user);
        if (listening) parameters.put("local", settings.includeLocalMedia());
        if (limit>0) parameters.put("limit", limit);
        String scope = "";
        if (!settings.videoIds().isEmpty()) {
            scope = " AND v.id IN (:videos)";
            parameters.put("videos", settings.videoIds().stream().map(Long::parseLong).toList());
        }
        return jdbc.sql("""
                SELECT s.id, s.learning_text, COALESCE(s.native_text,'') AS native_text, s.start_ms, s.end_ms,
                       v.id AS video_id, v.title, t.id AS track_id
                FROM subtitle_segment s JOIN subtitle_track t ON t.id=s.track_id
                JOIN video v ON v.id=t.video_id AND v.user_id=t.user_id
                WHERE v.user_id=:user AND t.status IN ('READY','PARTIAL') AND s.status='final'
                    AND (t.learning_language='en' OR t.learning_language LIKE 'en-%')
                    AND v.deleted_at IS NULL AND REGEXP_LIKE(s.learning_text,'[a-zA-Z]') AND
                """ + (listening ? """
                    s.start_ms>=0 AND s.end_ms-s.start_ms BETWEEN 350 AND 30000
                    AND (v.duration_ms IS NULL OR s.start_ms<v.duration_ms) AND CHAR_LENGTH(s.learning_text)<=450 AND
                    """ + PLAYABLE : "REGEXP_LIKE(s.native_text,'[一-鿿]')") + scope + (limit>0 ? " ORDER BY RAND() LIMIT :limit" : ""))
                .params(parameters).query((rs, row) -> new Card("video-line:" + rs.getString("id"), "sentence",
                        rs.getString("learning_text"), rs.getString("native_text"), List.of(), new Origin(rs.getString("video_id"),
                        rs.getString("title"), rs.getLong("start_ms"), rs.getString("track_id"), listening ? rs.getLong("end_ms") : null), null, null, listening && limit>0)).list();
    }

    private static List<Question> questions(List<Card> cards, Settings settings, int requested) {
        var unique = new LinkedHashMap<String, Card>();
        for (var card : cards) {
            if (card.english() == null || card.english().isBlank()) continue;
            if (!hasChinese(card.chinese()) && !(settings.modes().contains("listen-word") && card.wordAudio())
                    && !(settings.modes().contains("listen-line") && card.lineAudio())) continue;
            unique.merge(card.kind() + ":" + normalize(card.english()), card, (first, second) -> {
                if (!first.lineAudio() && second.lineAudio()) {
                    return new Card(first.id(), first.kind(), first.english(), first.chinese(), first.alternateEnglish(),
                            second.origin(), null, null, first.listeningOnly());
                }
                if (first.audioUs() == null && first.audioUk() == null && (second.audioUs() != null || second.audioUk() != null)) {
                    return new Card(first.id(), first.kind(), first.english(), first.chinese(), first.alternateEnglish(),
                            first.origin(), second.audioUs(), second.audioUk(), first.listeningOnly());
                }
                return first;
            });
        }
        var deck = new ArrayList<>(unique.values());
        Collections.shuffle(deck);
        // A small mixed set should include both kinds when both are available.
        if (requested>=2 && deck.size()>1 && settings.sources().contains("FAVORITE_WORDS")
                && settings.sources().contains("FAVORITE_LINES")) {
            for(int index=1;index<deck.size();index++){
                if(!deck.get(index).kind().equals(deck.getFirst().kind())){
                    Collections.swap(deck,1,index);
                    break;
                }
            }
        }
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
                boolean listening = mode.equals("listen-word") || mode.equals("listen-line");
                if (mode.equals("listen-word") && !card.wordAudio() || mode.equals("listen-line") && !card.lineAudio()) continue;
                if (!listening && (card.listeningOnly() || !hasChinese(card.chinese()))) continue;
                var question = makeQuestion(card,mode,deck);
                if (question==null || !listening && !seenPrompts.add(normalize(question.prompt()))) continue;
                result.add(question);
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
            if (candidate.listeningOnly() || !hasChinese(candidate.chinese()) || !candidate.kind().equals(card.kind())
                    || normalize(candidate.english()).equals(normalize(card.english()))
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
