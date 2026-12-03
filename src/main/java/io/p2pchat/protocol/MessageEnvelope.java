package io.p2pchat.protocol;

import io.p2pchat.crypto.Crypto;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * A chat message on the wire. The signature covers every field that matters, including the
 * recipient, so a message cannot be altered, re-attributed, or replayed to a different node.
 */
public record MessageEnvelope(
        @NotBlank @Size(max = 36) String messageId,
        @NotBlank @Size(max = 64) String senderId,
        @NotBlank @Size(max = 512) String senderPublicKey,
        @NotBlank @Size(max = 64) String recipientId,
        long sentAt,
        @NotBlank @Size(max = 4000) String body,
        @NotBlank @Size(max = 256) String signature) {

    public static byte[] signingBytes(String messageId, String senderId, String recipientId, long sentAt,
                                      String body) {
        return Crypto.canonical("p2pchat/message/v1", messageId, senderId, recipientId, Long.toString(sentAt),
                body);
    }

    /** True when the sender id is derived from the embedded key and that key signed the message. */
    public boolean hasValidSignature() {
        try {
            return senderId.equals(Crypto.fingerprint(senderPublicKey))
                    && Crypto.verify(senderPublicKey, signingBytes(messageId, senderId, recipientId, sentAt, body),
                    signature);
        } catch (RuntimeException e) {
            return false;
        }
    }
}
