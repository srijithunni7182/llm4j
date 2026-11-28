package io.github.llm4j.examples.tinker;

import io.github.llm4j.DefaultLLMClient;
import io.github.llm4j.LLMClient;
import io.github.llm4j.agent.ReActAgent;
import io.github.llm4j.config.LLMConfig;
import io.github.llm4j.provider.openai.OpenAiCompatibleProvider;
import io.github.llm4j.secret.EnvSecretStore;
import io.github.llm4j.secret.SecretRef;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Starts Tinker. A CLI entry point, so it prints to the console.
 *
 * <pre>
 *   serve  [--port 8787] [--host 127.0.0.1]   the face in a browser (default)
 *   chat                                       talk in the terminal; each reply is saved as MP3
 *   say    "question" [--out reply.mp3]        one question, one spoken answer
 *   radio  [--out orbit-report.mp3]            record an episode of the Orbit Report
 *   common: [--voice rex] [--model grok-4.20-0309-non-reasoning] [--mute]
 * </pre>
 */
public final class Main {

    static final String KEY_NAME = "XAI_API_KEY";
    static final String DEFAULT_MODEL = "grok-4.20-0309-non-reasoning";
    static final int DEFAULT_PORT = 8787;
    static final double TEMPERATURE = 0.8;
    static final Duration MODEL_TIMEOUT = Duration.ofSeconds(90);

    private Main() {}

    /** Parsed command line. */
    record Options(
            String command,
            List<String> words,
            String voice,
            String model,
            boolean mute,
            String host,
            int port,
            Path out) {

        static Options parse(String[] args) {
            String command = "serve";
            List<String> words = new ArrayList<>();
            String voice = XaiVoice.DEFAULT_VOICE;
            String model = DEFAULT_MODEL;
            boolean mute = false;
            String host = "127.0.0.1";
            int port = DEFAULT_PORT;
            Path out = null;
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "--voice" -> voice = value(args, ++i, a);
                    case "--model" -> model = value(args, ++i, a);
                    case "--mute" -> mute = true;
                    case "--host" -> host = value(args, ++i, a);
                    case "--port" -> port = Integer.parseInt(value(args, ++i, a));
                    case "--out" -> out = Path.of(value(args, ++i, a));
                    default -> {
                        if (a.startsWith("--")) throw new IllegalArgumentException("unknown option " + a);
                        if (i == 0 && List.of("serve", "chat", "say", "radio").contains(a)) command = a;
                        else words.add(a);
                    }
                }
            }
            return new Options(command, List.copyOf(words), voice, model, mute, host, port, out);
        }

        private static String value(String[] args, int i, String option) {
            if (i >= args.length) throw new IllegalArgumentException(option + " needs a value");
            return args[i];
        }
    }

    /**
     * Runs Tinker.
     *
     * @param args the command line, see the class comment
     * @throws Exception when Tinker cannot start
     */
    public static void main(String[] args) throws Exception {
        Options options = Options.parse(args);
        SecretRef key = SecretRef.of(EnvSecretStore.system(), KEY_NAME);
        if (!key.exists()) {
            System.err.println("Tinker needs " + KEY_NAME + " in the environment (an xAI key).");
            System.exit(2);
        }
        Web web = new PolicedWeb();
        try (CodeOracle oracle = new CodeOracle(web)) {
            Tinker tinker = build(options, key, web, oracle);
            switch (options.command()) {
                case "chat" -> chat(tinker, System.out);
                case "say" -> once(tinker.talk(String.join(" ", options.words())), options.out(), "tinker-reply.mp3");
                case "radio" -> once(tinker.radio(), options.out(), "orbit-report.mp3");
                default -> serve(tinker, options);
            }
        }
    }

    static Tinker build(Options options, SecretRef key, Web web, CodeOracle oracle) {
        LLMConfig config =
                LLMConfig.builder().apiKey(key).defaultModel(options.model()).timeout(MODEL_TIMEOUT).build();
        LLMClient brain = new DefaultLLMClient(OpenAiCompatibleProvider.xai(config));
        XaiVoice voice = new XaiVoice(web, key, options.voice());
        ReActAgent agent =
                ReActAgent.builder()
                        .llmClient(brain)
                        .addTools(new Senses(web, Clock.systemUTC()).all())
                        .addTool(oracle)
                        .instructions(Tinker.PERSONA)
                        .conversationHistory(Tinker.freshMemory())
                        .ttsProvider(voice)
                        .ttsModel(voice.getProviderName())
                        .autoPlayAudio(false) // MP3 goes to the browser or a file; Java Sound cannot play it
                        .maxIterations(Tinker.MAX_STEPS)
                        .temperature(TEMPERATURE)
                        .build();
        return new Tinker(agent, !options.mute());
    }

    private static void serve(Tinker tinker, Options options) throws IOException, InterruptedException {
        TinkerServer server = new TinkerServer(tinker, options.host(), options.port());
        server.start();
        System.out.println("Bzzt! Tinker is awake at http://" + options.host() + ":" + server.port() + "/");
        System.out.println("Voice: " + options.voice() + " | brain: " + options.model() + " | Ctrl-C to sleep.");
        Thread.currentThread().join();
    }

    private static void chat(Tinker tinker, PrintStream out) throws IOException {
        out.println("Bzzt! Tinker here. Ask me anything (blank line to quit).");
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        Path folder = Files.createDirectories(Path.of("tinker-out"));
        int turn = 0;
        for (String line = in.readLine(); line != null && !line.isBlank(); line = in.readLine()) {
            Tinker.Reply reply = tinker.talk(line);
            out.println(describe(reply));
            if (reply.audio().length > 0) {
                Path file = folder.resolve(String.format("%02d-%s.mp3", ++turn, reply.mood().tag()));
                Files.write(file, reply.audio());
                out.println("   (said out loud: " + file + ")");
            }
        }
    }

    private static void once(Tinker.Reply reply, Path out, String fallback) throws IOException {
        System.out.println(describe(reply));
        if (reply.audio().length > 0) {
            Path file = out == null ? Path.of(fallback) : out;
            Files.write(file, reply.audio());
            System.out.println("   (said out loud: " + file + ")");
        }
    }

    static String describe(Tinker.Reply reply) {
        String senses = reply.senses().isEmpty() ? "" : "  | senses: " + String.join(", ", reply.senses());
        return "[" + reply.mood().tag() + "] " + reply.words() + senses;
    }
}
