package io.lingua.workspace.vocabulary;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DictionaryNormalizationTest {
    @Test
    void foldsCapitalizationWhitespaceFullwidthAndCurlyApostrophe() {
        assertThat(DictionaryService.normalize("  ＬＥＴ’Ｓ　 ＧＯ  ")).isEqualTo("let's go");
    }

    @Test
    void searchTreatsSqlWildcardCharactersLiterally() {
        assertThat(DictionaryService.escapeLike("100%_!")).isEqualTo("100!%!_!!");
    }
}
