package io.lingua.workspace.ai;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SpeechTextTest {
    @Test
    void omitsEnglishAndChineseSoundOnlyCues() {
        for (String label : new String[] {"[DISTANT GUNSHOTS]", "（枪声）", "GRUNT", "[SFX:door slams]",
                "【远处脚步声、警笛声】", "<i>[MUSIC]</i>", "[BLANK_AUDIO]", "♪ ♫", "- [applause]",
                "Alice: (sighing)", "（传来一阵枪声）", "［遠くの銃声］", "発砲音", "【足音】", "（笑い声）", "**glass shattering**", "[applause and cheering]"}) {
            assertThat(SpeechText.dialogue(label)).as(label).isEmpty();
        }
    }

    @Test
    void stripsOnlyTheAnnotationInsideBilingualAndMultilineDialogue() {
        assertThat(SpeechText.dialogue("""
                [GRUNT] Wait here.
                （枪声）
                咱们（喘息）快走。
                Wait [gunshots]... I hear them.
                [GUARDS SHOUTING]"""))
                .isEqualTo("Wait here.\n咱们快走。\nWait... I hear them.");
        assertThat(SpeechText.dialogue("ALARM: Move now!")).isEqualTo("Move now!");
        assertThat(SpeechText.dialogue("（笑い声）もう行こう。")).isEqualTo("もう行こう。");
    }

    @Test
    void preservesSpokenDescriptionsAndUnrelatedParentheses() {
        assertThat(SpeechText.dialogue("Did you hear those gunshots?")).isEqualTo("Did you hear those gunshots?");
        assertThat(SpeechText.dialogue("Shots fired!")).isEqualTo("Shots fired!");
        assertThat(SpeechText.dialogue("枪声是从楼上传来的吗？")).isEqualTo("枪声是从楼上传来的吗？");
        assertThat(SpeechText.dialogue("I (really) liked the music.")).isEqualTo("I (really) liked the music.");
        assertThat(SpeechText.dialogue("銃声が聞こえた？")).isEqualTo("銃声が聞こえた？");
    }
}
