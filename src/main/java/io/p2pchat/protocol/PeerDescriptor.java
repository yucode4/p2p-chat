package io.p2pchat.protocol;

import io.p2pchat.crypto.Crypto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A node's self-signed routing record. Because only the key holder can sign it, descriptors
 * can be relayed by any peer during gossip without the relay being able to alter them.
 * {@code issuedAt} (epoch millis) orders versions: a newer descriptor replaces an older one.
 */
public record PeerDescriptor(
        @NotBlank @Size(max = 64) String nodeId,
        @NotBlank @Size(max = 512) String publicKey,
        @NotBlank @Size(max = 255) String address,
        @NotBlank @Size(max = 64) String displayName,
        long issuedAt,
        @NotBlank @Size(max = 256) String signature) {

    public static byte[] signingBytes(String nodeId, String publicKey, String address, String displayName,
                                      long issuedAt) {
        return Crypto.canonical("p2pchat/peer/v1", nodeId, publicKey, address, displayName,
                Long.toString(issuedAt));
    }

    /** True when the id is derived from the embedded key and that key signed the record. */
    public boolean hasValidSignature() {
        if (nodeId == null || publicKey == null || address == null || displayName == null || signature == null) {
            return false;
        }
        try {
            return nodeId.equals(Crypto.fingerprint(publicKey))
                    && Crypto.verify(publicKey, signingBytes(nodeId, publicKey, address, displayName, issuedAt),
                    signature);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
