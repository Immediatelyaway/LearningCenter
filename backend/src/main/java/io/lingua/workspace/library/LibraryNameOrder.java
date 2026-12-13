package io.lingua.workspace.library;

import java.text.Collator;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** A comparator scoped to one sort, so each distinct name is split only once. */
final class LibraryNameOrder implements Comparator<String> {
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern LEADING_ZEROES = Pattern.compile("^0+(?!$)");
    private final Collator text = Collator.getInstance(Locale.ROOT);
    private final Map<String,String[]> parts = new HashMap<>();

    LibraryNameOrder() {
        text.setStrength(Collator.PRIMARY);
    }

    @Override
    public int compare(String first, String second) {
        String[] left = parts.computeIfAbsent(first, LibraryNameOrder::split);
        String[] right = parts.computeIfAbsent(second, LibraryNameOrder::split);
        for (int index = 0; index < Math.min(left.length, right.length); index++) {
            int result = index % 2 == 0 ? text.compare(left[index], right[index])
                : compareNumbers(left[index], right[index]);
            if (result != 0) return result;
        }
        return Integer.compare(left.length, right.length);
    }

    private static String[] split(String name) {
        // Compatibility normalization also lets full-width digits sort numerically.
        String[] pieces = DIGITS.splitWithDelimiters(Normalizer.normalize(name, Normalizer.Form.NFKC), 0);
        for (int index = 1; index < pieces.length; index += 2) {
            pieces[index] = LEADING_ZEROES.matcher(pieces[index]).replaceFirst("");
        }
        return pieces;
    }

    private static int compareNumbers(String left, String right) {
        int length = Integer.compare(left.length(), right.length());
        return length == 0 ? left.compareTo(right) : length;
    }
}
