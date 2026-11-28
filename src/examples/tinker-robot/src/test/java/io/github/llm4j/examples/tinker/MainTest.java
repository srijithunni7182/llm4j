package io.github.llm4j.examples.tinker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class MainTest {

    @Test
    void servesByDefaultOnLoopback() {
        Main.Options options = Main.Options.parse(new String[0]);

        assertThat(options.command()).isEqualTo("serve");
        assertThat(options.host()).isEqualTo("127.0.0.1");
        assertThat(options.port()).isEqualTo(Main.DEFAULT_PORT);
        assertThat(options.voice()).isEqualTo(XaiVoice.DEFAULT_VOICE);
        assertThat(options.mute()).isFalse();
    }

    @Test
    void readsACommandItsWordsAndItsOptions() {
        Main.Options options = Main.Options.parse(
                new String[] {"say", "where", "is", "Izzy?", "--voice", "eve", "--out", "a.mp3", "--mute"});

        assertThat(options.command()).isEqualTo("say");
        assertThat(options.words()).containsExactly("where", "is", "Izzy?");
        assertThat(options.voice()).isEqualTo("eve");
        assertThat(options.out()).isEqualTo(Path.of("a.mp3"));
        assertThat(options.mute()).isTrue();
    }

    @Test
    void aCommandWordLaterInTheSentenceIsJustAWord() {
        assertThat(Main.Options.parse(new String[] {"say", "radio", "silence"}).words())
                .containsExactly("radio", "silence");
    }

    @Test
    void refusesAnUnknownOptionOrAMissingValue() {
        assertThatThrownBy(() -> Main.Options.parse(new String[] {"--loud"})).hasMessageContaining("--loud");
        assertThatThrownBy(() -> Main.Options.parse(new String[] {"--port"})).hasMessageContaining("needs a value");
    }

    @Test
    void describesAReplyWithItsMoodAndSenses() {
        Tinker.Reply reply = new Tinker.Reply(Mood.EXCITED, "Izzy!", List.of("where_is_the_iss"), null);

        assertThat(Main.describe(reply)).isEqualTo("[excited] Izzy!  | senses: where_is_the_iss");
        assertThat(reply.audio()).isEmpty();
    }
}
