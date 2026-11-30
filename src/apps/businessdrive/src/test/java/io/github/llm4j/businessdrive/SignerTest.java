package io.github.llm4j.businessdrive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SignerTest {

    private final Signer signer = new Signer(key((byte) 7));

    private static byte[] key(byte b) {
        byte[] k = new byte[Signer.MIN_KEY_BYTES];
        Arrays.fill(k, b);
        return k;
    }

    @Test
    void aTokenOpensOnlyTheAddressItWasMadeFor() {
        String token = signer.token("acme", "ana@example.com");
        assertThat(signer.verify("acme", token)).contains("ana@example.com");
    }

    @Test
    void aTokenFromAnotherWorkspaceOrKeyIsRefused() {
        String token = signer.token("acme", "ana@example.com");
        assertThat(signer.verify("other", token)).isEmpty();
        assertThat(new Signer(key((byte) 8)).verify("acme", token)).isEmpty();
    }

    @Test
    void aTokenWhoseAddressWasSwappedIsRefused() {
        String token = signer.token("acme", "ana@example.com");
        String other = signer.token("acme", "ben@example.com");
        String forged = other.substring(0, other.indexOf('.')) + token.substring(token.indexOf('.'));
        assertThat(signer.verify("acme", forged)).isEmpty();
        assertThat(signer.verify("acme", "garbage")).isEmpty();
        assertThat(signer.verify("acme", null)).isEmpty();
    }

    @Test
    void aShortKeyIsRefused() {
        assertThatThrownBy(() -> new Signer(new byte[16])).hasMessageContaining("32 bytes");
    }
}
