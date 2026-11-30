package io.github.llm4j.businessdrive;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Signs and checks the tokens in unsubscribe links, so a link opts out exactly the address it was
 * sent to and nobody can make one for another address. A token is the address (base64url) and an
 * HMAC-SHA256 of the workspace and the address; it is checked in constant time.
 */
public final class Signer {

    /** The shortest key accepted, in bytes. */
    public static final int MIN_KEY_BYTES = 32;

    private static final String ALGORITHM = "HmacSHA256";
    private final SecretKeySpec key;

    /** Signs with {@code key}, which is copied. */
    public Signer(byte[] key) {
        Objects.requireNonNull(key, "key");
        if (key.length < MIN_KEY_BYTES) throw new IllegalArgumentException("the signing key must be at least " + MIN_KEY_BYTES + " bytes");
        this.key = new SecretKeySpec(key.clone(), ALGORITHM);
    }

    /** The token for {@code email} in {@code workspace}. */
    public String token(String workspace, String email) {
        String address = Base64.getUrlEncoder().withoutPadding().encodeToString(email.getBytes(StandardCharsets.UTF_8));
        return address + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(mac(workspace + "\n" + email));
    }

    /** The address {@code token} was made for in {@code workspace}, when it is genuine. */
    public Optional<String> verify(String workspace, String token) {
        if (token == null) return Optional.empty();
        int dot = token.indexOf('.');
        if (dot <= 0 || dot != token.lastIndexOf('.')) return Optional.empty();
        try {
            String email = new String(Base64.getUrlDecoder().decode(token.substring(0, dot)), StandardCharsets.UTF_8);
            byte[] given = Base64.getUrlDecoder().decode(token.substring(dot + 1));
            return MessageDigest.isEqual(given, mac(workspace + "\n" + email)) ? Optional.of(email) : Optional.empty();
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private byte[] mac(String text) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("this Java cannot compute " + ALGORITHM, e);
        }
    }
}
