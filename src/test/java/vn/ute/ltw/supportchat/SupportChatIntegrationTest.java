package vn.ute.ltw.supportchat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.*;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;
import vn.ute.ltw.supportchat.dto.*;
import vn.ute.ltw.supportchat.model.RoomStatus;
import vn.ute.ltw.supportchat.model.SenderRole;

import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SupportChatIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void fullSupportFlow_restAndWebSocketStomp_shouldWorkEndToEnd() throws Exception {
        // 1. Customer creates a support room via REST
        CreateRoomRequest createReq = new CreateRoomRequest(
                "Nguyễn Văn A",
                "0909123456",
                "Hỗ trợ đơn hàng",
                "Đơn hàng #DH01 của tôi chưa giao."
        );

        ResponseEntity<RoomDetailDto> createRes = restTemplate.postForEntity(
                "/api/support/rooms",
                createReq,
                RoomDetailDto.class
        );
        assertThat(createRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(createRes.getBody()).isNotNull();
        String roomId = createRes.getBody().room().id();
        assertThat(createRes.getBody().room().status()).isEqualTo(RoomStatus.WAITING);
        assertThat(createRes.getBody().messages()).hasSize(2);

        // 2. Connect STOMP over SockJS client
        WebSocketStompClient stompClient = new WebSocketStompClient(
                new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient())))
        );
        MappingJackson2MessageConverter converter = new MappingJackson2MessageConverter();
        converter.setObjectMapper(objectMapper);
        stompClient.setMessageConverter(converter);

        String wsUrl = "ws://localhost:" + port + "/ws-support";
        StompSession session = stompClient.connectAsync(wsUrl, new StompSessionHandlerAdapter() {})
                .get(5, TimeUnit.SECONDS);

        BlockingQueue<ChatMessageDto> receivedMessages = new LinkedBlockingQueue<>();
        session.subscribe("/topic/room." + roomId, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return ChatMessageDto.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                receivedMessages.offer((ChatMessageDto) payload);
            }
        });

        // Wait briefly for subscription to register
        Thread.sleep(200);

        // 3. Agent accepts the room over WebSocket
        session.send("/app/agent.accept/" + roomId, Map.of("agentName", "Agent Kiệt"));
        ChatMessageDto acceptMsg = receivedMessages.poll(5, TimeUnit.SECONDS);
        assertThat(acceptMsg).isNotNull();
        assertThat(acceptMsg.senderRole()).isEqualTo(SenderRole.SYSTEM);
        assertThat(acceptMsg.content()).contains("Agent Kiệt");

        // 4. Agent sends a chat message over WebSocket
        session.send("/app/chat.send/" + roomId, new ChatMessageRequest(
                "Agent Kiệt",
                SenderRole.AGENT,
                "Chào bạn, mình đang kiểm tra đơn #DH01 nhé!"
        ));
        ChatMessageDto chatMsg = receivedMessages.poll(5, TimeUnit.SECONDS);
        assertThat(chatMsg).isNotNull();
        assertThat(chatMsg.senderRole()).isEqualTo(SenderRole.AGENT);
        assertThat(chatMsg.content()).contains("#DH01");

        // 5. Close room over WebSocket
        session.send("/app/chat.close/" + roomId, Map.of("closedBy", "Agent Kiệt"));
        ChatMessageDto closeMsg = receivedMessages.poll(5, TimeUnit.SECONDS);
        assertThat(closeMsg).isNotNull();
        assertThat(closeMsg.content()).contains("kết thúc");

        // 6. Customer submits rating via REST
        ResponseEntity<SupportRoomDto> ratingRes = restTemplate.postForEntity(
                "/api/support/rooms/" + roomId + "/rating",
                new RatingRequest(5, "Hỗ trợ rất nhanh và nhiệt tình!"),
                SupportRoomDto.class
        );
        assertThat(ratingRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ratingRes.getBody()).isNotNull();
        assertThat(ratingRes.getBody().status()).isEqualTo(RoomStatus.CLOSED);
        assertThat(ratingRes.getBody().rating()).isEqualTo(5);

        session.disconnect();
        stompClient.stop();
    }

    @Test
    void pagesAndStaticAssets_shouldLoadSuccessfully() {
        List<String> paths = List.of(
                "/",
                "/agent",
                "/css/support-chat.css",
                "/js/customer-chat.js",
                "/js/agent-chat.js",
                "/webjars/sockjs-client/1.5.1/sockjs.min.js",
                "/webjars/stomp-websocket/2.3.4/stomp.min.js",
                "/api/support/rooms",
                "/api/support/stats"
        );

        for (String path : paths) {
            ResponseEntity<String> res = restTemplate.getForEntity(path, String.class);
            assertThat(res.getStatusCode())
                    .as("Expected 200 OK for %s", path)
                    .isEqualTo(HttpStatus.OK);
        }
    }

    @Test
    void validationAndNotFound_shouldReturnProperHttpStatus() {
        ResponseEntity<String> notFoundRes = restTemplate.getForEntity(
                "/api/support/rooms/non-existent-id",
                String.class
        );
        assertThat(notFoundRes.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> badCreateRes = restTemplate.postForEntity(
                "/api/support/rooms",
                new CreateRoomRequest("   ", null, "Hỗ trợ", null),
                String.class
        );
        assertThat(badCreateRes.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
