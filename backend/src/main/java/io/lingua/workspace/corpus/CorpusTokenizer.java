package io.lingua.workspace.corpus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

public final class CorpusTokenizer {
    private static final Pattern TOKEN = Pattern.compile(
            "[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:['’＇][\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*)*");

    public record Span(int start, int end) {}
    public record Token(String form, Span span) {}

    public List<Token> split(String text) {
        var result = new ArrayList<Token>();
        var matcher = TOKEN.matcher(text);
        while (matcher.find()) {
            String form = Normalizer.normalize(matcher.group(), Normalizer.Form.NFKC)
                    .replace('’', '\'').toLowerCase(Locale.ROOT);
            result.add(new Token(form, new Span(matcher.start(), matcher.end())));
        }
        return result;
    }

    List<Span> matches(String text, List<String> phrase, Set<String> forms) {
        var tokens = split(text);
        var matches = new ArrayList<Span>();
        for (int index = 0; index + phrase.size() <= tokens.size(); index++) {
            if (phrase.size() == 1 && forms.contains(tokens.get(index).form())) {
                matches.add(tokens.get(index).span());
            } else if (phrase.size() > 1 && matchesPhrase(tokens, index, phrase)) {
                matches.add(new Span(tokens.get(index).span().start(), tokens.get(index + phrase.size() - 1).span().end()));
            }
        }
        return matches;
    }

    private boolean matchesPhrase(List<Token> tokens, int start, List<String> phrase) {
        for (int offset = 0; offset < phrase.size(); offset++) {
            if (!tokens.get(start + offset).form().equals(phrase.get(offset))) return false;
        }
        return true;
    }
}
