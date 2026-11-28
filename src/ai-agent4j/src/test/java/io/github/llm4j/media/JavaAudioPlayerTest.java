package io.github.llm4j.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JavaAudioPlayerTest {

    private static final byte[] MP3_WITH_TAG = {'I', 'D', '3', 4, 0, 0, 0, 0, 0, 0};
    private static final byte[] MP3_FRAME = {(byte) 0xFF, (byte) 0xF3, 0x44, (byte) 0xC4};

    @TempDir Path dir;

    @Test
    void makingAPlayerWritesNothingToDisk() {
        Path cache = dir.resolve("cache");

        new JavaAudioPlayer();
        @SuppressWarnings("deprecation")
        JavaAudioPlayer withCache = new JavaAudioPlayer(cache);

        assertThat(withCache).isNotNull();
        assertThat(cache).doesNotExist();
    }

    @Test
    void playingWritesNothingToDiskWhateverTheSession() throws Exception {
        @SuppressWarnings("deprecation")
        JavaAudioPlayer player = new JavaAudioPlayer(dir.resolve("cache"));

        player.play(wav(), "../../escaped");
        player.play(MP3_WITH_TAG, "session");

        try (var files = Files.walk(dir)) {
            assertThat(files.filter(Files::isRegularFile)).isEmpty();
        }
    }

    @Test
    void anUnplayableFormatIsSkippedWithoutThrowing() {
        JavaAudioPlayer player = new JavaAudioPlayer();

        assertThatCode(() -> player.play(MP3_WITH_TAG)).doesNotThrowAnyException();
        assertThatCode(() -> player.play(new byte[] {1, 2, 3})).doesNotThrowAnyException();
        assertThatCode(() -> player.play(new byte[0])).doesNotThrowAnyException();
        assertThatCode(() -> player.play((byte[]) null)).doesNotThrowAnyException();
    }

    @Test
    void aMissingFileIsSkippedWithoutThrowing() {
        JavaAudioPlayer player = new JavaAudioPlayer();

        assertThatCode(() -> player.play(new File(dir.toFile(), "nope.wav")))
                .doesNotThrowAnyException();
        assertThatCode(() -> player.play((File) null)).doesNotThrowAnyException();
    }

    @Test
    void namesTheFormatItWasGiven() throws Exception {
        assertThat(JavaAudioPlayer.formatOf(MP3_WITH_TAG)).isEqualTo("MP3");
        assertThat(JavaAudioPlayer.formatOf(MP3_FRAME)).isEqualTo("MP3");
        assertThat(JavaAudioPlayer.formatOf(wav())).isEqualTo("WAV");
        assertThat(JavaAudioPlayer.formatOf("OggS....".getBytes())).isEqualTo("Ogg");
        assertThat(JavaAudioPlayer.formatOf("fLaC....".getBytes())).isEqualTo("FLAC");
        assertThat(JavaAudioPlayer.formatOf(new byte[] {1, 2})).isEqualTo("unknown");
    }

    /** A tenth of a second of silence, as a real WAV file. */
    private static byte[] wav() throws Exception {
        AudioFormat format = new AudioFormat(8000, 16, 1, true, false);
        byte[] silence = new byte[1600];
        try (AudioInputStream in =
                        new AudioInputStream(
                                new java.io.ByteArrayInputStream(silence), format, 800);
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            AudioSystem.write(in, AudioFileFormat.Type.WAVE, out);
            return out.toByteArray();
        }
    }
}
