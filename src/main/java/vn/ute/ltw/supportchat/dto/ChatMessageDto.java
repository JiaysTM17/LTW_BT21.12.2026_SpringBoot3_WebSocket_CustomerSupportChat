package vn.ute.ltw.supportchat.dto;

import vn.ute.ltw.supportchat.model.ChatMessage;
import vn.ute.ltw.supportchat.model.MessageType;
import vn.ute.ltw.supportchat.model.SenderRole;

import java.time.Instant;

public record ChatMessageDto(
        Long id,
        String roomId,
        String senderName,
        SenderRole senderRole,
        MessageType type,
        String content,
        Instant timestamp
) {
    public static ChatMessageDto fromEntity(ChatMessage msg) {
        return new ChatMessageDto(
                msg.getId(),
                msg.getRoomId(),
                msg.getSenderName(),
                msg.getSenderRole(),
                msg.getType(),
                msg.getContent(),
                msg.getTimestamp()
        );
    }
}
