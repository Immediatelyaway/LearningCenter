package io.lingua.workspace.ai;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Removes common SDH and ASR sound annotations from automatically generated dialogue. */
final class SpeechText {
    static final String INSTRUCTION = """
            Keep spoken words only. Omit non-speech annotations and environmental sounds such as gunfire,
            explosions, footsteps, breathing, laughter, silence, and music. If a subtitle mixes spoken words
            with a sound annotation, keep the spoken words. Do not omit spoken dialogue that mentions a sound.
            """;

    private static final Pattern ANNOTATION = Pattern.compile(
            "\\[([^\\[\\]]+)\\]|［([^［］]+)］|\\(([^()]+)\\)|（([^（）]+)）|【([^【】]+)】|\\*{1,2}([^*]+)\\*{1,2}");
    private static final Pattern FORMATTING = Pattern.compile("(?i)</?(?:i|b|u)>|♪|♫");
    private static final Pattern LABEL_START = Pattern.compile(
            "^(?:(?:sfx|se|sound effects?|sound|audio|环境音|音效|背景音|効果音|環境音)\\s*:\\s*|sfx\\s+|(?:传来|响起|伴随)(?:一阵)?\\s*)");
    private static final Pattern LABEL_END = Pattern.compile("[\\s.!…。，！]+$");
    private static final Pattern COMPOUND = Pattern.compile("\\s*(?:[,;/、；，]|\\band\\b|\\bwith\\b|以及|伴随)\\s*");
    private static final Pattern SPACES = Pattern.compile("[\\p{Zs}\\t]+");
    private static final Pattern PUNCTUATION_SPACES = Pattern.compile(" +(?=[,.!?，。！？、])|(?<=\\p{IsHan}) (?=\\p{IsHan})");
    private static final Pattern ORPHAN_SPEAKER = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} .'’_-]{0,39}[:：]");
    private static final Pattern SOUND = Pattern.compile("""
            (?ix)
            (?:(?:distant|nearby|background|ambient|loud|soft|faint|sudden|heavy|rapid|continuous|
                 muffled|indistinct|increasing|sustained|dramatic|upbeat|ominous)\\s+)*
            (?: gun\\s*(?:shots?|fire|firing)|gun\\s+cocking|machine\\s*gun\\s+fire|
                explosions?|detonations?|booms?|bangs?|ricochets?|thuds?|footsteps?|applause|cheering|
                doorbells?|sirens?|alarms?|beeps?|buzzing|whistling|music|bgm|sfx|sound\\s+effects?|
                noise|static|wind|thunder|rain|silence|blank\\s+audio|no\\s+speech|inaudible|
                unintelligible|indistinct\\s+chatter|crowd\\s+noise|background\\s+chatter|
                grunts?|grunting|groans?|groaning|sighs?|sighing|sigh\\s+of\\s+relief|
                gasps?|gasping|panting|breathing|coughs?|coughing|sneezes?|sneezing|
                laughs?|laughing|laughter|screams?|screaming|sobs?|sobbing|crying|
                clapping|snoring|humming|mumbling|chuckles?|chuckling|knocks?|knocking )
            (?:\\s+(?:in\\s+the\\s+distance|in\\s+the\\s+background|offscreen|nearby|softly|loudly))?
            |
            (?:(?:远处|附近|背景|微弱|响亮|隐约|密集|连续|一阵|几声)\\s*)*
            (?: 枪声|枪响|步枪声|机关枪声|开枪声|爆炸声|轰鸣声|撞击声|脚步声|敲门声|关门声|开门声|
                警报声|警笛声|哔哔声|汽笛声|引擎声|刹车声|雷声|雨声|风声|海浪声|狗叫声|鸟叫声|
                玻璃破碎声|玻璃碎裂声|杂音|噪音|环境音|音效|无语音|静音|沉默|听不清|
                呻吟|呻吟声|叹气|叹气声|喘息|喘息声|呼吸声|咳嗽|咳嗽声|打喷嚏|笑声|哭声|尖叫|
                尖叫声|掌声|欢呼声|音乐|背景音乐|背景杂音 )
            (?:响起|持续|停止|消失)?
            |
            (?:槍聲|槍響|爆炸聲|腳步聲|笑聲|音樂)
            |
            (?:(?:遠くの|近くの|大きな|小さな|突然の)\\s*)*
            (?: 銃声|発砲音|爆発音|足音|笑い声|咳払い|ため息|拍手|悲鳴|物音|話し声|
                音楽|効果音|環境音|警報音|サイレン|風の音|雨音|ノック音|雑音 )
            """);
    private static final Pattern STAGE_DIRECTION = Pattern.compile("""
            (?ix)
            (?:(?:suspenseful|tense|ominous|orchestral|instrumental)\\s+music | growling | (?:all|people)\\s+(?:screaming|shouting|cheering) |
            (?:singing|chanting|speaking|talking)(?:\\s+in\\s+(?:a\\s+)?(?:foreign|another|unknown|unidentified|an\\s+unknown)\\s+language)?|
                (?:外语|外文)(?:演唱|唱歌|歌声|对白)|歌声) |
            (?: (?:music|applause|alarm|sirens?|gunshots?|gunfire)\\s+(?:plays?|starts?|stops?|rings?|fades?|continues?|sounds?)|
                (?:doors?|windows?)\\s+(?:slams?|opens?|closes?|creaks?|slamming|opening|closing|creaking)|
                (?:glass\\s+(?:breaks?|shatters?|breaking|shattering))|
                (?:gunfire|gunshots?|thunder|explosions?|fire|wind|rain)\\s+
                  (?:crackling|rumbling|echoing|roaring|booming|howling|pattering|continues?|in\\s+the\\s+distance) |
                (?:(?:car|truck|vehicle)\\s+)?engines?\\s+(?:revving|revs?|roaring|roars?|starts?)|
                (?:dogs?\\s+(?:barks?|barking)|birds?\\s+(?:chirps?|chirping))|
                shots?\\s+fired|
                (?:man|woman|child|someone|crowd|audience|people|guards?|soldiers?)\\s+
                  (?:grunts?|sighs?|gasps?|laughs?|coughs?|screams?|cries|cheers?|shouts?|shouting)|
                (?:玻璃(?:破碎|碎裂)|音乐播放|人群欢呼|狗吠|有人笑|门(?:开了|关上)) )
            """);

    private SpeechText() {}

    static String dialogue(String value) {
        if (value == null || value.isBlank()) return "";
        return value.lines().map(SpeechText::cleanLine).filter(line -> !line.isEmpty())
                .collect(Collectors.joining("\n"));
    }

    private static String cleanLine(String line) {
        String text = FORMATTING.matcher(line).replaceAll("").strip();
        String cleaned = ANNOTATION.matcher(text).replaceAll(match -> {
            for (int i = 1; i <= match.groupCount(); i++) {
                String label = match.group(i);
                if (label != null && isSound(label, true)) return " ";
            }
            return Matcher.quoteReplacement(match.group());
        }).strip();
        if (!cleaned.equals(text)) {
            if (ORPHAN_SPEAKER.matcher(cleaned).matches()) return "";
            cleaned = PUNCTUATION_SPACES.matcher(SPACES.matcher(cleaned).replaceAll(" ")).replaceAll("");
        }
        int delimiter = firstColon(cleaned);
        if (delimiter >= 0 && isSound(cleaned.substring(0, delimiter), false)) {
            cleaned = cleaned.substring(delimiter + 1).stripLeading();
        }
        if (!cleaned.codePoints().anyMatch(Character::isLetterOrDigit) || isSound(cleaned, false)) return "";
        return cleaned;
    }

    private static int firstColon(String text) {
        int ascii = text.indexOf(':');
        int wide = text.indexOf('：');
        return ascii < 0 ? wide : wide < 0 ? ascii : Math.min(ascii, wide);
    }

    private static boolean isSound(String value, boolean annotated) {
        String label = Normalizer.normalize(value, Normalizer.Form.NFKC).replace('_', ' ').strip();
        // Standalone descriptive phrases are treated as directions only in the uppercase SDH convention.
        boolean stageDirection = annotated || label.codePoints().anyMatch(Character::isUpperCase)
                && label.equals(label.toUpperCase(Locale.ROOT));
        label = LABEL_END.matcher(label.toLowerCase(Locale.ROOT)).replaceAll("");
        label = LABEL_START.matcher(label).replaceFirst("");
        if (isSoundPart(label, stageDirection)) return true;
        String[] parts = COMPOUND.split(label);
        if (parts.length < 2) return false;
        for (String part : parts) {
            if (!isSoundPart(part.strip(), stageDirection)) return false;
        }
        return true;
    }

    private static boolean isSoundPart(String label, boolean stageDirection) {
        return SOUND.matcher(label).matches() || stageDirection && STAGE_DIRECTION.matcher(label).matches();
    }
}
