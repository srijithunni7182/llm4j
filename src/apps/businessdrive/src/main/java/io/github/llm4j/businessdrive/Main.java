package io.github.llm4j.businessdrive;

import io.github.llm4j.budget.PriceTable;
import io.github.llm4j.businessdrive.channels.Connectors;
import io.github.llm4j.businessdrive.channels.LiveConnectors;
import io.github.llm4j.businessdrive.offline.Demo;
import io.github.llm4j.businessdrive.offline.OfflineModels;
import io.github.llm4j.businessdrive.offline.RecordingConnectors;
import io.github.llm4j.businessdrive.server.DriveServer;
import io.github.llm4j.businessdrive.server.Tokens;
import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.workspace.Workspaces;
import io.github.llm4j.loom.execution.DefaultLLMClientFactory;
import io.github.llm4j.loom.execution.LLMClientFactory;
import io.github.llm4j.secret.EncryptedFileSecretStore;
import io.github.llm4j.secret.MasterKey;
import io.github.llm4j.secret.SecretRef;
import io.github.llm4j.secret.SecretStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * Starts BusinessDrive.
 *
 * <pre>
 * BusinessDrive serve [--offline] [--port 8790] [--bind 127.0.0.1] [--script businessdrive.loom]
 *                     [--config workspaces] [--data var/businessdrive]
 *                     [--secrets .loom/secrets.store] [--secrets-key-file .loom/secrets.key]
 * BusinessDrive token
 * </pre>
 *
 * <p>{@code serve --offline} runs with stand-in models, fake channels and the demo workspace (or the
 * workspaces in {@code --config}, if there are any): no key, no network, no cost. Without it,
 * everything is real, so it refuses to start without what it cannot run safely without: the
 * workspaces, the encrypted secret store, the signing key for unsubscribe links (the secret {@value
 * #SIGNING_KEY}, base64, at least 32 bytes) and a price table beside the script (the credit
 * allowance is in money). {@code token} prints a new API token and the SHA-256 to put in a
 * workspace file.
 */
public final class Main {

    /** The secret that holds the key unsubscribe links are signed with. */
    public static final String SIGNING_KEY = "businessdrive-signing-key";

    private static final int DEFAULT_PORT = 8790;

    private Main() {}

    /** Runs the command. */
    public static void main(String[] args) throws IOException {
        List<String> options = List.of(args);
        String command = options.isEmpty() ? "" : options.get(0);
        switch (command) {
            case "serve" -> serve(options);
            case "token" -> {
                String token = Tokens.generate();
                System.out.println("token:   " + token + "   (give this to the person once; it is not stored)");
                System.out.println("sha256:  " + AuditLog.sha256(token) + "   (put this in the workspace file as tokenSha256 or leadTokenSha256)");
            }
            default -> {
                System.err.println("usage: BusinessDrive serve [--offline] [options] | BusinessDrive token");
                System.exit(2);
            }
        }
    }

    private static void serve(List<String> options) throws IOException {
        boolean offline = options.contains("--offline");
        Path script = Path.of(option(options, "--script", "businessdrive.loom"));
        Path config = Path.of(option(options, "--config", "workspaces"));
        Path data = Path.of(option(options, "--data", "var/businessdrive"));
        int port = Integer.parseInt(option(options, "--port", String.valueOf(DEFAULT_PORT)));
        InetAddress bind = InetAddress.getByName(option(options, "--bind", "127.0.0.1"));
        String policies = policies(script.toAbsolutePath().getParent().resolve("policies"));

        Drive drive;
        LLMClientFactory models;
        PriceTable prices = null;
        UnaryOperator<io.github.llm4j.loom.host.LoomHost.Builder> setup = UnaryOperator.identity();
        String demoToken = null;
        if (offline) {
            Workspaces workspaces;
            if (Files.isDirectory(config)) {
                workspaces = Workspaces.load(config);
            } else {
                demoToken = Tokens.generate();
                workspaces = new Workspaces(List.of(Demo.workspace(AuditLog.sha256(demoToken))));
            }
            Connectors connectors = new RecordingConnectors(RecordingConnectors.cannedWeb(Demo.pages()));
            byte[] key = new byte[Signer.MIN_KEY_BYTES];
            new SecureRandom().nextBytes(key);
            drive = new Drive(workspaces, data.resolve("workspaces"), connectors, Clock.systemUTC(), policies, new Signer(key));
            models = new OfflineModels();
        } else {
            Workspaces workspaces = Workspaces.load(config);
            Path store = Path.of(option(options, "--secrets", ".loom/secrets.store"));
            Path keyFile = Path.of(option(options, "--secrets-key-file", store.toString().replaceFirst("\\.store$", "") + ".key"));
            SecretStore secrets = EncryptedFileSecretStore.open(store, MasterKey.fromFile(keyFile));
            if (!secrets.contains(SIGNING_KEY)) throw new IllegalStateException("the secret store has no " + SIGNING_KEY + ": add 32 random bytes, base64, before serving live");
            byte[] key = Base64.getDecoder().decode(SecretRef.of(secrets, SIGNING_KEY).resolve());
            Path priceFile = script.resolveSibling("prices.properties");
            if (!Files.isRegularFile(priceFile)) throw new IllegalStateException("there is no " + priceFile + ": the credit allowance is in money, so every model needs a price");
            prices = PriceTable.load(priceFile);
            drive = new Drive(workspaces, data.resolve("workspaces"), new LiveConnectors(secrets), Clock.systemUTC(), policies, new Signer(key));
            models = new DefaultLLMClientFactory();
            setup = builder -> builder.secretStore(secrets);
        }

        BusinessDrive app = new BusinessDrive(script, data.resolve("runs"), drive, models, prices, setup);
        app.startSchedules();
        if (demoToken != null) Demo.seed(drive, app);
        DriveServer server = new DriveServer(app, new InetSocketAddress(bind, port));
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.close();
            app.close();
        }));
        System.out.println("BusinessDrive is serving on http://" + bind.getHostAddress() + ":" + server.port()
                + " (" + (offline ? "offline: stand-in models, fake channels" : "live") + ")");
        if (demoToken != null) {
            System.out.println("Sign in to the console with this token (the demo admin, Asha; it is made anew each start): " + demoToken);
        }
    }

    /** The fingerprint of the policy files: the SHA-256 of their names and texts, in name order. */
    static String policies(Path dir) {
        if (!Files.isDirectory(dir)) throw new IllegalStateException("there is no policies folder at " + dir);
        StringBuilder all = new StringBuilder();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path p : files.filter(f -> f.toString().endsWith(".md")).sorted().toList()) {
                all.append(p.getFileName()).append('\n').append(Files.readString(p)).append('\n');
            }
        } catch (IOException e) {
            throw new UncheckedIOException("the policies in " + dir + " could not be read", e);
        }
        return "sha256:" + AuditLog.sha256(all.toString()).substring(0, 16);
    }

    private static String option(List<String> options, String name, String fallback) {
        int at = options.indexOf(name);
        if (at < 0) return fallback;
        if (at + 1 >= options.size()) throw new IllegalArgumentException(name + " needs a value");
        return options.get(at + 1);
    }
}
