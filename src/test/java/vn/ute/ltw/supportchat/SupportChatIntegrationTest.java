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

    @Test
    void aiAssistant_shouldAutoReplyOnTopicInWaitingRoom_andSupportAgentSuggest() throws Exception {
        CreateRoomRequest createReq = new CreateRoomRequest(
                "Trương Gia Kiệt",
                "0909000111",
                "Hỗ trợ đơn hàng",
                "Đơn cảu tui tới đâu rồi"
        );
        ResponseEntity<RoomDetailDto> createRes = restTemplate.postForEntity(
                "/api/support/rooms",
                createReq,
                RoomDetailDto.class
        );
        assertThat(createRes.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String roomId = createRes.getBody().room().id();

        WebSocketStompClient stompClient = new WebSocketStompClient(
                new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient())))
        );
        MappingJackson2MessageConverter converter = new MappingJackson2MessageConverter();
        converter.setObjectMapper(objectMapper);
        stompClient.setMessageConverter(converter);

        StompSession session = stompClient.connectAsync("ws://localhost:" + port + "/ws-support", new StompSessionHandlerAdapter() {})
                .get(5, TimeUnit.SECONDS);

        BlockingQueue<ChatMessageDto> received = new LinkedBlockingQueue<>();
        session.subscribe("/topic/room." + roomId, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return ChatMessageDto.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                received.offer((ChatMessageDto) payload);
            }
        });

        // Wait for async AI reply to the initial message or send an off-topic message
        ChatMessageDto aiOrderReply = received.poll(5, TimeUnit.SECONDS);
        if (aiOrderReply == null) {
            // If initial async reply finished before subscription, check DB via REST
            ResponseEntity<RoomDetailDto> detailRes = restTemplate.getForEntity("/api/support/rooms/" + roomId, RoomDetailDto.class);
            assertThat(detailRes.getBody()).isNotNull();
            assertThat(detailRes.getBody().messages())
                    .anyMatch(m -> m.senderRole() == SenderRole.AI && m.content().contains("mã đơn hàng"));
        } else {
            assertThat(aiOrderReply.senderRole()).isEqualTo(SenderRole.AI);
            assertThat(aiOrderReply.content()).contains("mã đơn hàng");
        }

        // Test off-topic question -> AI should stay on-topic and decline politely
        session.send("/app/chat.send/" + roomId, new ChatMessageRequest(
                "Trương Gia Kiệt",
                SenderRole.CUSTOMER,
                "Hôm nay thời tiết thế nào, giải toán giúp tôi"
        ));

        ChatMessageDto customerEcho = received.poll(5, TimeUnit.SECONDS);
        assertThat(customerEcho).isNotNull();
        assertThat(customerEcho.senderRole()).isEqualTo(SenderRole.CUSTOMER);

        ChatMessageDto aiOffTopicReply = received.poll(5, TimeUnit.SECONDS);
        assertThat(aiOffTopicReply).isNotNull();
        assertThat(aiOffTopicReply.senderRole()).isEqualTo(SenderRole.AI);
        assertThat(aiOffTopicReply.content()).contains("Hỗ trợ đơn hàng");

        // Test order lookup for #DH01 -> AI should look up and return verified status
        session.send("/app/chat.send/" + roomId, new ChatMessageRequest(
                "Trương Gia Kiệt",
                SenderRole.CUSTOMER,
                "#DH01"
        ));

        ChatMessageDto orderCodeEcho = received.poll(5, TimeUnit.SECONDS);
        assertThat(orderCodeEcho).isNotNull();
        ChatMessageDto aiLookupReply = received.poll(5, TimeUnit.SECONDS);
        assertThat(aiLookupReply).isNotNull();
        assertThat(aiLookupReply.senderRole()).isEqualTo(SenderRole.AI);
        assertThat(aiLookupReply.content()).contains("DH01").contains("Đang giao hàng");

        // Test multi-turn order-attribute follow-up ("khi nào nhận được" remembers #DH01)
        session.send("/app/chat.send/" + roomId, new ChatMessageRequest(
                "Trương Gia Kiệt",
                SenderRole.CUSTOMER,
                "Vậy khi nào nhận được vậy, chờ lâu quá bực mình thật"
        ));
        assertThat(received.poll(5, TimeUnit.SECONDS)).isNotNull();
        ChatMessageDto aiFollowUpReply = received.poll(5, TimeUnit.SECONDS);
        assertThat(aiFollowUpReply).isNotNull();
        assertThat(aiFollowUpReply.senderRole()).isEqualTo(SenderRole.AI);
        assertThat(aiFollowUpReply.content())
                .contains("xin lỗi")
                .contains("DH01")
                .contains("18:00");

        // Test explicit human handoff
        session.send("/app/chat.send/" + roomId, new ChatMessageRequest(
                "Trương Gia Kiệt",
                SenderRole.CUSTOMER,
                "Cho tôi gặp nhân viên thật"
        ));
        assertThat(received.poll(5, TimeUnit.SECONDS)).isNotNull();
        ChatMessageDto aiHandoffReply = received.poll(5, TimeUnit.SECONDS);
        assertThat(aiHandoffReply).isNotNull();
        assertThat(aiHandoffReply.senderRole()).isEqualTo(SenderRole.AI);
        assertThat(aiHandoffReply.content()).contains("ưu tiên");

        // Test anxious customer psychology ("sợ mất tiền") -> AI reassures first
        session.send("/app/chat.send/" + roomId, new ChatMessageRequest(
                "Trương Gia Kiệt",
                SenderRole.CUSTOMER,
                "Tôi bị trừ tiền 2 lần sợ mất tiền quá"
        ));
        assertThat(received.poll(5, TimeUnit.SECONDS)).isNotNull();
        ChatMessageDto aiAnxiousReply = received.poll(5, TimeUnit.SECONDS);
        assertThat(aiAnxiousReply).isNotNull();
        assertThat(aiAnxiousReply.senderRole()).isEqualTo(SenderRole.AI);
        assertThat(aiAnxiousReply.content()).contains("yên tâm").contains("1–3 ngày làm việc");

        // Test Agent AI Suggest endpoint
        ResponseEntity<Map> suggestRes = restTemplate.postForEntity(
                "/api/support/rooms/" + roomId + "/ai-suggest",
                null,
                Map.class
        );
        assertThat(suggestRes.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(suggestRes.getBody()).isNotNull();
        assertThat(suggestRes.getBody().get("suggestion").toString()).isNotBlank();

        session.disconnect();
        stompClient.stop();
    }
}
