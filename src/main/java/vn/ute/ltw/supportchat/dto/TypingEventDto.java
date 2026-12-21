package vn.ute.ltw.supportchat.dto;

import vn.ute.ltw.supportchat.model.SenderRole;

public record TypingEventDto(
        String roomId,
        String senderName,
        SenderRole senderRole,
        boolean typing
) {
}
