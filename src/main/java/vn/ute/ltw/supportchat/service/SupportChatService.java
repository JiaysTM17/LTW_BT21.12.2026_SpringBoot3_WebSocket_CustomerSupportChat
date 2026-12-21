package vn.ute.ltw.supportchat.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import vn.ute.ltw.supportchat.dto.*;
import vn.ute.ltw.supportchat.model.*;
import vn.ute.ltw.supportchat.repository.ChatMessageRepository;
import vn.ute.ltw.supportchat.repository.SupportRoomRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Service
public class SupportChatService {

    private static final Logger log = LoggerFactory.getLogger(SupportChatService.class);
    private static final String AI_SENDER_NAME = "Trợ lý AI CSKH";

    private final SupportRoomRepository roomRepository;
    private final ChatMessageRepository messageRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final AiSupportService aiSupportService;

    public SupportChatService(
            SupportRoomRepository roomRepository,
            ChatMessageRepository messageRepository,
            SimpMessagingTemplate messagingTemplate,
            AiSupportService aiSupportService) {
        this.roomRepository = roomRepository;
        this.messageRepository = messageRepository;
        this.messagingTemplate = messagingTemplate;
        this.aiSupportService = aiSupportService;
    }

    @Transactional
    public RoomDetailDto createRoom(CreateRoomRequest request) {
        SupportRoom room = new SupportRoom();
        room.setCustomerName(request.customerName().trim());
        room.setCustomerContact(request.customerContact() != null ? request.customerContact().trim() : null);
        room.setTopic(request.topic().trim());
        room.setStatus(RoomStatus.WAITING);

        String initialMsg = request.initialMessage() != null ? request.initialMessage().trim() : "";
        if (!initialMsg.isEmpty()) {
            room.setLastMessagePreview(truncatePreview(initialMsg));
            room.setUnreadForAgent(1);
        } else {
            room.setLastMessagePreview("Yêu cầu hỗ trợ mới: " + room.getTopic());
            room.setUnreadForAgent(1);
        }

        room = roomRepository.save(room);

        ChatMessage welcomeMsg = messageRepository.save(new ChatMessage(
                room.getId(),
                "Hệ thống",
                SenderRole.SYSTEM,
                MessageType.SYSTEM,
                "Phiên hỗ trợ #" + room.getId().substring(0, 8).toUpperCase()
                        + " đã được tạo cho chủ đề \"" + room.getTopic()
                        + "\". Trợ lý AI sẽ hỗ trợ ngay trong khi chờ nhân viên CSKH."
        ));

        List<ChatMessageDto> messages = new java.util.ArrayList<>();
        messages.add(ChatMessageDto.fromEntity(welcomeMsg));

        if (!initialMsg.isEmpty()) {
            ChatMessage firstMsg = messageRepository.save(new ChatMessage(
                    room.getId(),
                    room.getCustomerName(),
                    SenderRole.CUSTOMER,
                    MessageType.CHAT,
                    initialMsg
            ));
            messages.add(ChatMessageDto.fromEntity(firstMsg));
            scheduleAiAutoReplyAfterCommit(room.getId(), initialMsg);
        }

        SupportRoomDto roomDto = SupportRoomDto.fromEntity(room);
        broadcastRoomUpdate(roomDto);

        return new RoomDetailDto(roomDto, messages);
    }

    @Transactional(readOnly = true)
    public List<SupportRoomDto> getAllRooms(RoomStatus status) {
        List<SupportRoom> rooms = (status == null)
                ? roomRepository.findAllByOrderByUpdatedAtDesc()
                : roomRepository.findByStatusOrderByUpdatedAtDesc(status);
        return rooms.stream().map(SupportRoomDto::fromEntity).toList();
    }

    @Transactional(readOnly = true)
    public RoomDetailDto getRoomDetail(String roomId) {
        SupportRoom room = findRoomOrThrow(roomId);
        List<ChatMessageDto> messages = messageRepository.findByRoomIdOrderByTimestampAsc(roomId)
                .stream()
                .map(ChatMessageDto::fromEntity)
                .toList();
        return new RoomDetailDto(SupportRoomDto.fromEntity(room), messages);
    }

    @Transactional
    public ChatMessageDto sendMessage(String roomId, ChatMessageRequest request) {
        if (request == null || request.content() == null || request.content().trim().isEmpty()) {
            return null;
        }
        SupportRoom room = findRoomOrThrow(roomId);
        if (room.getStatus() == RoomStatus.CLOSED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phiên hỗ trợ đã kết thúc.");
        }

        SenderRole role = request.senderRole() != null ? request.senderRole() : SenderRole.CUSTOMER;
        String senderName = (request.senderName() != null && !request.senderName().trim().isEmpty())
                ? request.senderName().trim()
                : (role == SenderRole.AGENT ? "Nhân viên CSKH" : room.getCustomerName());
        String content = request.content().trim();

        ChatMessage saved = messageRepository.save(new ChatMessage(
                roomId,
                senderName,
                role,
                MessageType.CHAT,
                content
        ));

        room.setLastMessagePreview(truncatePreview(content));
        room.setUpdatedAt(Instant.now());
        if (role == SenderRole.CUSTOMER) {
            room.setUnreadForAgent(room.getUnreadForAgent() + 1);
        } else if (role == SenderRole.AGENT) {
            room.setUnreadForAgent(0);
            if (room.getStatus() == RoomStatus.WAITING) {
                room.setStatus(RoomStatus.ACTIVE);
                room.setAgentName(senderName);
            }
        }
        SupportRoom updatedRoom = roomRepository.save(room);

        ChatMessageDto messageDto = ChatMessageDto.fromEntity(saved);
        messagingTemplate.convertAndSend("/topic/room." + roomId, messageDto);
        broadcastRoomUpdate(SupportRoomDto.fromEntity(updatedRoom));

        // Trigger AI auto-reply only while waiting for a human agent
        if (role == SenderRole.CUSTOMER && updatedRoom.getStatus() == RoomStatus.WAITING) {
            scheduleAiAutoReplyAfterCommit(roomId, content);
        }

        return messageDto;
    }

    @Transactional(readOnly = true)
    public Map<String, String> suggestReplyForAgent(String roomId) {
        SupportRoom room = findRoomOrThrow(roomId);
        List<ChatMessage> history = messageRepository.findByRoomIdOrderByTimestampAsc(roomId);
        String lastCustomerMsg = "";
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i).getSenderRole() == SenderRole.CUSTOMER) {
                lastCustomerMsg = history.get(i).getContent();
                break;
            }
        }
        if (lastCustomerMsg.isEmpty()) {
            lastCustomerMsg = "Khách hàng cần hỗ trợ chủ đề " + room.getTopic();
        }
        String suggestion = aiSupportService.generateReply(room, history, lastCustomerMsg);
        return Map.of("suggestion", suggestion != null ? suggestion : "");
    }

    private void scheduleAiAutoReplyAfterCommit(String roomId, String customerQuestion) {
        if (!aiSupportService.isAiEnabled()) {
            return;
        }
        Runnable task = () -> CompletableFuture.runAsync(() -> processAiAutoReply(roomId, customerQuestion));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private void processAiAutoReply(String roomId, String customerQuestion) {
        try {
            // Brief natural delay so the customer's own message renders first
            Thread.sleep(250);

            SupportRoom room = roomRepository.findById(roomId).orElse(null);
            if (room == null || room.getStatus() != RoomStatus.WAITING) {
                return;
            }

            messagingTemplate.convertAndSend("/topic/room." + roomId + ".typing",
                    new TypingEventDto(roomId, "Trợ lý AI đang phân tích câu hỏi", SenderRole.AI, true));
            Thread.sleep(600);

            messagingTemplate.convertAndSend("/topic/room." + roomId + ".typing",
                    new TypingEventDto(roomId, "Trợ lý AI đang kiểm tra dữ liệu hỗ trợ", SenderRole.AI, true));

            if (!aiSupportService.isUsingExternalLlm()) {
                Thread.sleep(650);
            }

            List<ChatMessage> recentMessages = messageRepository.findByRoomIdOrderByTimestampAsc(roomId);
            String reply = aiSupportService.generateReply(room, recentMessages, customerQuestion);

            messagingTemplate.convertAndSend("/topic/room." + roomId + ".typing",
                    new TypingEventDto(roomId, AI_SENDER_NAME, SenderRole.AI, false));

            if (reply == null || reply.isBlank()) {
                return;
            }

            // Re-check status in case a human agent accepted while AI was generating
            SupportRoom latestRoom = roomRepository.findById(roomId).orElse(null);
            if (latestRoom == null || latestRoom.getStatus() != RoomStatus.WAITING) {
                return;
            }

            ChatMessage aiMsg = messageRepository.save(new ChatMessage(
                    roomId,
                    AI_SENDER_NAME,
                    SenderRole.AI,
                    MessageType.CHAT,
                    reply.trim()
            ));

            String previewPrefix = aiSupportService.needsPriorityAttention(customerQuestion) ? "[ƯU TIÊN - AI] " : "[AI] ";
            latestRoom.setLastMessagePreview(previewPrefix + truncatePreview(reply.trim()));
            latestRoom.setUpdatedAt(Instant.now());
            latestRoom = roomRepository.save(latestRoom);

            messagingTemplate.convertAndSend("/topic/room." + roomId, ChatMessageDto.fromEntity(aiMsg));
            broadcastRoomUpdate(SupportRoomDto.fromEntity(latestRoom));
        } catch (Exception ex) {
            log.warn("Failed to process AI auto-reply for room {}: {}", roomId, ex.getMessage());
            messagingTemplate.convertAndSend("/topic/room." + roomId + ".typing",
                    new TypingEventDto(roomId, AI_SENDER_NAME, SenderRole.AI, false));
        }
    }

    @Transactional
    public SupportRoomDto acceptRoom(String roomId, String agentName) {
        SupportRoom room = findRoomOrThrow(roomId);
        if (room.getStatus() == RoomStatus.CLOSED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Phiên hỗ trợ đã đóng.");
        }

        String resolvedAgent = (agentName != null && !agentName.trim().isEmpty())
                ? agentName.trim()
                : "Nhân viên CSKH";

        boolean wasWaiting = room.getStatus() == RoomStatus.WAITING;
        room.setStatus(RoomStatus.ACTIVE);
        room.setAgentName(resolvedAgent);
        room.setUnreadForAgent(0);
        room.setUpdatedAt(Instant.now());
        room = roomRepository.save(room);

        if (wasWaiting) {
            ChatMessage sysMsg = messageRepository.save(new ChatMessage(
                    roomId,
                    "Hệ thống",
                    SenderRole.SYSTEM,
                    MessageType.ACCEPT,
                    "Nhân viên " + resolvedAgent + " đã tiếp nhận và tham gia hỗ trợ."
            ));
            messagingTemplate.convertAndSend("/topic/room." + roomId, ChatMessageDto.fromEntity(sysMsg));
        }

        SupportRoomDto dto = SupportRoomDto.fromEntity(room);
        broadcastRoomUpdate(dto);
        return dto;
    }

    @Transactional
    public SupportRoomDto markRoomReadByAgent(String roomId) {
        SupportRoom room = findRoomOrThrow(roomId);
        if (room.getUnreadForAgent() > 0) {
            room.setUnreadForAgent(0);
            room = roomRepository.save(room);
            SupportRoomDto dto = SupportRoomDto.fromEntity(room);
            broadcastRoomUpdate(dto);
            return dto;
        }
        return SupportRoomDto.fromEntity(room);
    }

    @Transactional
    public SupportRoomDto closeRoom(String roomId, String closedBy) {
        SupportRoom room = findRoomOrThrow(roomId);
        if (room.getStatus() == RoomStatus.CLOSED) {
            return SupportRoomDto.fromEntity(room);
        }

        Instant now = Instant.now();
        room.setStatus(RoomStatus.CLOSED);
        room.setClosedAt(now);
        room.setUpdatedAt(now);
        room.setUnreadForAgent(0);
        room = roomRepository.save(room);

        String actor = (closedBy != null && !closedBy.trim().isEmpty()) ? closedBy.trim() : "Hệ thống";
        ChatMessage sysMsg = messageRepository.save(new ChatMessage(
                roomId,
                "Hệ thống",
                SenderRole.SYSTEM,
                MessageType.CLOSE,
                "Phiên hỗ trợ đã được kết thúc bởi " + actor + ". Cảm ơn quý khách đã sử dụng dịch vụ!"
        ));

        messagingTemplate.convertAndSend("/topic/room." + roomId, ChatMessageDto.fromEntity(sysMsg));
        SupportRoomDto dto = SupportRoomDto.fromEntity(room);
        broadcastRoomUpdate(dto);
        return dto;
    }

    @Transactional
    public SupportRoomDto submitRating(String roomId, RatingRequest request) {
        SupportRoom room = findRoomOrThrow(roomId);
        room.setRating(request.rating());
        room.setFeedback(request.feedback() != null ? request.feedback().trim() : null);
        room.setUpdatedAt(Instant.now());
        room = roomRepository.save(room);

        SupportRoomDto dto = SupportRoomDto.fromEntity(room);
        broadcastRoomUpdate(dto);
        return dto;
    }

    private SupportRoom findRoomOrThrow(String roomId) {
        return roomRepository.findById(roomId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Không tìm thấy phiên hỗ trợ."));
    }

    private void broadcastRoomUpdate(SupportRoomDto roomDto) {
        messagingTemplate.convertAndSend("/topic/agent/rooms", roomDto);
    }

    private String truncatePreview(String text) {
        if (text.length() <= 80) {
            return text;
        }
        return text.substring(0, 77) + "...";
    }
}
