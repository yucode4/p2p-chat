package io.p2pchat.message;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import io.p2pchat.protocol.DeliveryReceipt;
import io.p2pchat.protocol.MessageEnvelope;
import jakarta.validation.Valid;

/** Inbound message delivery from other nodes. */
@RestController
public class P2pMessageController {

    private final MessageService messages;

    public P2pMessageController(MessageService messages) {
        this.messages = messages;
    }

    @PostMapping("/p2p/messages")
    DeliveryReceipt receive(@Valid @RequestBody MessageEnvelope envelope) {
        return messages.receive(envelope);
    }
}
