package vn.ute.ltw.supportchat.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionConnectedEvent;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active WebSocket/STOMP sessions and broadcasts live connection counts.
 */
@Component
public class WebSocketEventListener {

    private static final Logger log = LoggerFactory.getLogger(WebSocketEventListener.class);

    private final SimpMessagingTemplate messagingTemplate;
    private final Set<String> activeSessionIds = ConcurrentHashMap.newKeySet();

    public WebSocketEventListener(SimpMessagingTemplate messagingTemplate) {
        this.messagingTemplate = messagingTemplate;
    }

    @EventListener
    public void handleWebSocketConnectListener(SessionConnectedEvent event) {
        StompHeaderAccessor headerAccessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = headerAccessor.getSessionId();
        if (sessionId != null) {
            activeSessionIds.add(sessionId);
            log.info("WebSocket connected: sessionId={}, activeSessions={}", sessionId, activeSessionIds.size());
            broadcastStats();
        }
    }

    @EventListener
    public void handleWebSocketDisconnectListener(SessionDisconnectEvent event) {
        StompHeaderAccessor headerAccessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = headerAccessor.getSessionId();
        if (sessionId != null) {
            activeSessionIds.remove(sessionId);
            log.info("WebSocket disconnected: sessionId={}, activeSessions={}", sessionId, activeSessionIds.size());
            broadcastStats();
        }
    }

    public int getActiveSessionCount() {
        return activeSessionIds.size();
    }

    private void broadcastStats() {
        messagingTemplate.convertAndSend("/topic/stats", Map.of("activeConnections", activeSessionIds.size()));
    }
}
