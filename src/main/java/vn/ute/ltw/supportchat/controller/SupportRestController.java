package vn.ute.ltw.supportchat.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import vn.ute.ltw.supportchat.config.WebSocketEventListener;
import vn.ute.ltw.supportchat.dto.*;
import vn.ute.ltw.supportchat.model.RoomStatus;
import vn.ute.ltw.supportchat.service.SupportChatService;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/support")
public class SupportRestController {

    private final SupportChatService supportChatService;
    private final WebSocketEventListener webSocketEventListener;

    public SupportRestController(
            SupportChatService supportChatService,
            WebSocketEventListener webSocketEventListener) {
        this.supportChatService = supportChatService;
        this.webSocketEventListener = webSocketEventListener;
    }

    @PostMapping("/rooms")
    @ResponseStatus(HttpStatus.CREATED)
    public RoomDetailDto createRoom(@Valid @RequestBody CreateRoomRequest request) {
        return supportChatService.createRoom(request);
    }

    @GetMapping("/rooms")
    public List<SupportRoomDto> getRooms(@RequestParam(required = false) RoomStatus status) {
        return supportChatService.getAllRooms(status);
    }

    @GetMapping("/rooms/{roomId}")
    public RoomDetailDto getRoomDetail(@PathVariable String roomId) {
        return supportChatService.getRoomDetail(roomId);
    }

    @PostMapping("/rooms/{roomId}/read")
    public SupportRoomDto markRoomRead(@PathVariable String roomId) {
        return supportChatService.markRoomReadByAgent(roomId);
    }

    @PostMapping("/rooms/{roomId}/ai-suggest")
    public Map<String, String> suggestAiReply(@PathVariable String roomId) {
        return supportChatService.suggestReplyForAgent(roomId);
    }

    @PostMapping("/rooms/{roomId}/rating")
    public SupportRoomDto submitRating(
            @PathVariable String roomId,
            @Valid @RequestBody RatingRequest request) {
        return supportChatService.submitRating(roomId, request);
    }

    @GetMapping("/stats")
    public Map<String, Object> getStats() {
        return Map.of("activeConnections", webSocketEventListener.getActiveSessionCount());
    }
}
