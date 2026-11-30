package io.github.llm4j.businessdrive.server;

import io.github.llm4j.businessdrive.store.AuditLog;
import io.github.llm4j.businessdrive.workspace.Workspace;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;

/**
 * API and webhook tokens. Only a token's SHA-256 is ever stored; a presented token is hashed and
 * compared in constant time.
 */
public final class Tokens {

    private static final int TOKEN_BYTES = 32;

    private Tokens() {}

    /** A new random token, to hand to a person or a webhook once. */
    public static String generate() {
        byte[] bytes = new byte[TOKEN_BYTES];
        new SecureRandom().nextBytes(bytes);
        return "bd_" + HexFormat.of().formatHex(bytes);
    }

    /** Whether {@code presented} is the token whose SHA-256 is {@code sha256}. An empty hash matches nothing. */
    public static boolean matches(String presented, String sha256) {
        if (presented == null || sha256 == null || sha256.isEmpty()) return false;
        byte[] given = AuditLog.sha256(presented).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(given, sha256.getBytes(StandardCharsets.US_ASCII));
    }

    /** The person of {@code w} whose token {@code presented} is. */
    public static Optional<Workspace.Person> person(Workspace w, String presented) {
        Workspace.Person found = null;
        for (Workspace.Person p : w.people()) if (matches(presented, p.tokenSha256())) found = p; // no early exit: time does not depend on who matched
        return Optional.ofNullable(found);
    }
}
