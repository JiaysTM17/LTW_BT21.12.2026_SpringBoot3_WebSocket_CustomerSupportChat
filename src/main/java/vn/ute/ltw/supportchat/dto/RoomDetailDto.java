package vn.ute.ltw.supportchat.dto;

import java.util.List;

public record RoomDetailDto(
        SupportRoomDto room,
        List<ChatMessageDto> messages
) {
}
