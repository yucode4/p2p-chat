package io.p2pchat.message;

import java.time.Instant;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Local user's messaging API. */
@RestController
@RequestMapping("/api/messages")
public class MessageApiController {

    public record SendRequest(@NotBlank @Size(max = 64) String recipientId,
                              @NotBlank @Size(max = 4000) String body) {
    }

    public record MessageView(String id, Message.Direction direction, String peerId, String senderId,
                              String recipientId, String body, Instant sentAt, Message.Status status,
                              int attempts, Instant completedAt, String lastError) {

        static MessageView of(Message message) {
            return new MessageView(message.getId(), message.getDirection(), message.getPeerId(),
                    message.getSenderId(), message.getRecipientId(), message.getBody(),
                    Instant.ofEpochMilli(message.getSentAt()), message.getStatus(), message.getAttempts(),
                    message.getCompletedAt(), message.getLastError());
        }
    }

    private final MessageService messages;

    public MessageApiController(MessageService messages) {
        this.messages = messages;
    }

    /** 202: the message is durably queued; poll the conversation to watch it become DELIVERED. */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    MessageView send(@Valid @RequestBody SendRequest request) {
        return MessageView.of(messages.send(request.recipientId(), request.body()));
    }

    @GetMapping
    List<MessageView> conversation(@RequestParam String peerId, @RequestParam(defaultValue = "100") int limit) {
        return messages.conversation(peerId, limit).stream().map(MessageView::of).toList();
    }
}
