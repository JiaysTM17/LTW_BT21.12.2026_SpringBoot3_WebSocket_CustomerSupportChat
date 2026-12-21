package vn.ute.ltw.supportchat.controller;

import org.springframework.messaging.handler.annotation.DestinationVariable;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;
import vn.ute.ltw.supportchat.dto.ChatMessageRequest;
import vn.ute.ltw.supportchat.dto.TypingEventDto;
import vn.ute.ltw.supportchat.service.SupportChatService;

import java.util.Map;

/**
 * STOMP WebSocket message handlers for real-time customer support chat.
 */
@Controller
public class SupportWebSocketController {

    private final SupportChatService supportChatService;
    private final SimpMessagingTemplate messagingTemplate;

    public SupportWebSocketController(
            SupportChatService supportChatService,
            SimpMessagingTemplate messagingTemplate) {
        this.supportChatService = supportChatService;
        this.messagingTemplate = messagingTemplate;
    }

    @MessageMapping("/chat.send/{roomId}")
    public void sendMessage(
            @DestinationVariable String roomId,
            @Payload ChatMessageRequest request) {
        supportChatService.sendMessage(roomId, request);
    }

    @MessageMapping("/chat.typing/{roomId}")
    public void typing(
            @DestinationVariable String roomId,
            @Payload TypingEventDto typingEvent) {
        TypingEventDto payload = new TypingEventDto(
                roomId,
                typingEvent.senderName(),
                typingEvent.senderRole(),
                typingEvent.typing()
        );
        messagingTemplate.convertAndSend("/topic/room." + roomId + ".typing", payload);
    }

    @MessageMapping("/agent.accept/{roomId}")
    public void acceptRoom(
            @DestinationVariable String roomId,
            @Payload(required = false) Map<String, String> payload) {
        String agentName = payload != null ? payload.get("agentName") : null;
        supportChatService.acceptRoom(roomId, agentName);
    }

    @MessageMapping("/chat.close/{roomId}")
    public void closeRoom(
            @DestinationVariable String roomId,
            @Payload(required = false) Map<String, String> payload) {
        String closedBy = payload != null ? payload.get("closedBy") : null;
        supportChatService.closeRoom(roomId, closedBy);
    }
}
