package io.p2pchat.protocol;

import io.p2pchat.crypto.Crypto;

/**
 * Signed acknowledgement from the recipient. The sender only marks a message delivered
 * after checking this against the recipient's known key, so an impostor answering at the
 * recipient's address cannot make messages silently disappear.
 */
public record DeliveryReceipt(String messageId, String recipientId, boolean duplicate, String signature) {

    public static byte[] signingBytes(String messageId, String senderId, String recipientId) {
        return Crypto.canonical("p2pchat/receipt/v1", messageId, senderId, recipientId);
    }

    public boolean isValidFor(String expectedMessageId, String senderId, String expectedRecipientId,
                              String recipientPublicKey) {
        return expectedMessageId.equals(messageId)
                && expectedRecipientId.equals(recipientId)
                && signature != null
                && Crypto.verify(recipientPublicKey, signingBytes(messageId, senderId, recipientId), signature);
    }
}
