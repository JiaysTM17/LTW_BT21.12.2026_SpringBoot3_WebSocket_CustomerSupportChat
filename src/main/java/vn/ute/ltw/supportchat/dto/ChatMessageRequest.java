package vn.ute.ltw.supportchat.dto;

import vn.ute.ltw.supportchat.model.SenderRole;

public record ChatMessageRequest(
        String senderName,
        SenderRole senderRole,
        String content
) {
}
