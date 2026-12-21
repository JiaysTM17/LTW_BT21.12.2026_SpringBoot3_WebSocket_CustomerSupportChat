package vn.ute.ltw.supportchat.dto;

import vn.ute.ltw.supportchat.model.RoomStatus;
import vn.ute.ltw.supportchat.model.SupportRoom;

import java.time.Instant;

public record SupportRoomDto(
        String id,
        String customerName,
        String customerContact,
        String topic,
        String agentName,
        RoomStatus status,
        String lastMessagePreview,
        int unreadForAgent,
        Integer rating,
        String feedback,
        Instant createdAt,
        Instant updatedAt,
        Instant closedAt
) {
    public static SupportRoomDto fromEntity(SupportRoom room) {
        return new SupportRoomDto(
                room.getId(),
                room.getCustomerName(),
                room.getCustomerContact(),
                room.getTopic(),
                room.getAgentName(),
                room.getStatus(),
                room.getLastMessagePreview(),
                room.getUnreadForAgent(),
                room.getRating(),
                room.getFeedback(),
                room.getCreatedAt(),
                room.getUpdatedAt(),
                room.getClosedAt()
        );
    }
}
