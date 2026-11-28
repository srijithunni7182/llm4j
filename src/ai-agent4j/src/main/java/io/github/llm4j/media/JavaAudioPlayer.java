package io.github.llm4j.media;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.UnsupportedAudioFileException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Plays audio on this machine's speakers through Java Sound, blocking until it finishes.
 *
 * <p>Java Sound plays WAV, AIFF and AU. It cannot play MP3, Ogg or FLAC, which several speech
 * providers return: such audio is skipped with one warning that names the format, and nothing is
 * thrown. Audio is played from memory; nothing is written to disk.
 */
public class JavaAudioPlayer implements AudioPlayer {

    private static final Logger logger = LoggerFactory.getLogger(JavaAudioPlayer.class);
    private static final int MP3_SYNC = 0xE0;

    /** A player with no setup: nothing is created until something is played. */
    public JavaAudioPlayer() {}

    /**
     * A player that once cached each clip under {@code cacheDir}.
     *
     * @param cacheDir no longer used
     * @deprecated audio is now played from memory, and nothing is written to disk; use {@link
     *     #JavaAudioPlayer()}
     */
    @Deprecated(since = "6.2.0", forRemoval = true)
    public JavaAudioPlayer(Path cacheDir) {
        this();
    }

    @Override
    public void play(byte[] audioData) {
        if (audioData == null || audioData.length == 0) return;
        try (AudioInputStream audio =
                AudioSystem.getAudioInputStream(
                        new BufferedInputStream(new ByteArrayInputStream(audioData)))) {
            play(audio);
        } catch (UnsupportedAudioFileException e) {
            logger.warn(
                    "Java Sound cannot play {} audio, so it was not played; give the agent an"
                            + " AudioPlayer that can, or ask the provider for WAV",
                    formatOf(audioData));
        } catch (IOException e) {
            logger.warn("Could not read the audio to play it: {}", e.getMessage());
        }
    }

    /** Plays the audio; the session does not change how. */
    @Override
    public void play(byte[] audioData, String sessionId) {
        play(audioData);
    }

    @Override
    public void play(File audioFile) {
        if (audioFile == null || !audioFile.isFile()) {
            logger.warn("Audio file not found: {}", audioFile);
            return;
        }
        try (AudioInputStream audio = AudioSystem.getAudioInputStream(audioFile)) {
            play(audio);
        } catch (UnsupportedAudioFileException e) {
            logger.warn("Java Sound cannot play {}, so it was not played", audioFile.getName());
        } catch (IOException e) {
            logger.warn("Could not read {} to play it: {}", audioFile, e.getMessage());
        }
    }

    private static void play(AudioInputStream audio) throws IOException {
        DataLine.Info info = new DataLine.Info(Clip.class, audio.getFormat());
        if (!AudioSystem.isLineSupported(info)) {
            logger.warn("This machine cannot play audio in {}", audio.getFormat());
            return;
        }
        try (Clip clip = (Clip) AudioSystem.getLine(info)) {
            CountDownLatch finished = new CountDownLatch(1);
            clip.addLineListener(
                    event -> {
                        if (event.getType() == LineEvent.Type.STOP) finished.countDown();
                    });
            clip.open(audio);
            clip.start();
            finished.await();
        } catch (LineUnavailableException | IllegalArgumentException e) {
            logger.warn("No audio line to play on: {}", e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The audio format the bytes start with, for a message: MP3, WAV, Ogg, FLAC or unknown. */
    static String formatOf(byte[] audio) {
        if (startsWith(audio, "ID3")) return "MP3";
        if (audio.length >= 2 && (audio[0] & 0xFF) == 0xFF && (audio[1] & MP3_SYNC) == MP3_SYNC)
            return "MP3";
        if (startsWith(audio, "RIFF")) return "WAV";
        if (startsWith(audio, "OggS")) return "Ogg";
        if (startsWith(audio, "fLaC")) return "FLAC";
        return "unknown";
    }

    private static boolean startsWith(byte[] audio, String magic) {
        if (audio.length < magic.length()) return false;
        for (int i = 0; i < magic.length(); i++) {
            if (audio[i] != magic.charAt(i)) return false;
        }
        return true;
    }
}
