package vn.ute.ltw.supportchat.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import vn.ute.ltw.supportchat.model.ChatMessage;
import vn.ute.ltw.supportchat.model.SenderRole;
import vn.ute.ltw.supportchat.model.SupportRoom;

import java.text.Normalizer;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Generates concise, strictly on-topic AI customer support replies.
 * Uses Gemini API when configured, and falls back to a focused Vietnamese intent engine.
 */
@Service
public class AiSupportService {

    private static final Logger log = LoggerFactory.getLogger(AiSupportService.class);
    private static final Pattern ORDER_CODE_PATTERN = Pattern.compile("(?i)(#?[a-z]{1,4}\\d{2,10}|#\\d{3,10})");

    private final boolean aiEnabled;
    private final String geminiApiKey;
    private final String geminiModel;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public AiSupportService(
            @Value("${app.ai.enabled:true}") boolean aiEnabled,
            @Value("${app.ai.gemini.api-key:}") String geminiApiKey,
            @Value("${app.ai.gemini.model:gemini-2.5-flash}") String geminiModel,
            ObjectMapper objectMapper) {
        this.aiEnabled = aiEnabled;
        this.geminiApiKey = geminiApiKey != null ? geminiApiKey.trim() : "";
        this.geminiModel = geminiModel;
        this.objectMapper = objectMapper;

        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.restClient = RestClient.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .requestFactory(factory)
                .build();
    }

    public boolean isAiEnabled() {
        return aiEnabled;
    }

    public String generateReply(SupportRoom room, List<ChatMessage> recentMessages, String latestCustomerMessage) {
        if (!aiEnabled) {
            return null;
        }
        String cleanQuestion = latestCustomerMessage != null ? latestCustomerMessage.trim() : "";
        if (cleanQuestion.isEmpty()) {
            return null;
        }

        if (!geminiApiKey.isEmpty()) {
            String geminiReply = callGeminiApi(room, recentMessages, cleanQuestion);
            if (geminiReply != null && !geminiReply.isBlank()) {
                return geminiReply.trim();
            }
        }

        return generateFocusedLocalReply(room, cleanQuestion);
    }

    private String callGeminiApi(SupportRoom room, List<ChatMessage> recentMessages, String latestCustomerMessage) {
        try {
            String systemPrompt = """
                    Bạn là Trợ lý AI Chăm sóc Khách hàng (CSKH) chuyên nghiệp.
                    QUY TẮC BẮT BUỘC:
                    1. Chỉ trả lời ĐÚNG TRỌNG TÂM câu hỏi hiện tại của khách hàng và bám sát chủ đề phiên hỗ trợ: "%s".
                    2. Trả lời ngắn gọn, rõ ràng (tối đa 2-4 câu) bằng tiếng Việt lịch sự. Không lan man, không chào hỏi dài dòng lặp lại.
                    3. KHÔNG bịa đặt thông tin nội bộ (không tự bịa trạng thái giao hàng, số tiền, ngày giờ cụ thể nếu khách chưa cung cấp). Nếu cần mã đơn hàng hoặc mã giao dịch để kiểm tra, hãy hỏi đúng thông tin đó.
                    4. Nếu câu hỏi KHÔNG liên quan đến hỗ trợ khách hàng/dịch vụ (lạc đề như hỏi toán, lập trình, thời tiết, chuyện phiếm...), hãy từ chối lịch sự trong 1 câu và mời khách quay lại chủ đề "%s".
                    """.formatted(room.getTopic(), room.getTopic());

            StringBuilder historyBuilder = new StringBuilder();
            int start = Math.max(0, recentMessages.size() - 8);
            for (int i = start; i < recentMessages.size(); i++) {
                ChatMessage msg = recentMessages.get(i);
                if (msg.getSenderRole() == SenderRole.SYSTEM) continue;
                String roleLabel = switch (msg.getSenderRole()) {
                    case CUSTOMER -> "Khách hàng";
                    case AGENT -> "Nhân viên CSKH";
                    case AI -> "Trợ lý AI";
                    case SYSTEM -> "Hệ thống";
                };
                historyBuilder.append(roleLabel).append(": ").append(msg.getContent()).append("\n");
            }

            String userContent = "Lịch sử hội thoại gần đây:\n" + historyBuilder
                    + "\nCâu hỏi mới nhất cần trả lời đúng trọng tâm: " + latestCustomerMessage;

            Map<String, Object> body = Map.of(
                    "systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
                    "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", userContent)))),
                    "generationConfig", Map.of(
                            "temperature", 0.2,
                            "maxOutputTokens", 220
                    )
            );

            String responseJson = restClient.post()
                    .uri("/v1beta/models/{model}:generateContent?key={key}", geminiModel, geminiApiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            if (responseJson == null) return null;
            JsonNode root = objectMapper.readTree(responseJson);
            JsonNode textNode = root.path("candidates").path(0).path("content").path("parts").path(0).path("text");
            return textNode.isMissingNode() ? null : textNode.asText();
        } catch (Exception ex) {
            log.warn("Gemini API call failed, falling back to local intent engine: {}", ex.getMessage());
            return null;
        }
    }

    /**
     * Focused, deterministic Vietnamese CSKH responder that keeps answers strictly on-topic.
     */
    String generateFocusedLocalReply(SupportRoom room, String rawMessage) {
        String normalized = normalizeVietnamese(rawMessage);
        String topicNorm = normalizeVietnamese(room.getTopic());
        String orderCode = extractOrderCode(rawMessage);

        // 1. Off-topic detection (avoid rambling on unrelated queries)
        if (containsAny(normalized,
                "thoi tiet", "giai toan", "phuong trinh", "viet code", "lap trinh",
                "ke chuyen", "truyen cuoi", "bong da", "xo so", "nau an", "bai hat")) {
            return "Mình là Trợ lý AI hỗ trợ khách hàng nên chỉ giải đáp các vấn đề thuộc chủ đề \""
                    + room.getTopic() + "\". Bạn vui lòng cho mình biết thông tin cần hỗ trợ về dịch vụ nhé!";
        }

        // 2. Greeting / Thank you
        if (isShortGreeting(normalized)) {
            return "Chào " + room.getCustomerName() + ", mình là Trợ lý AI CSKH. Bạn vui lòng nêu cụ thể vấn đề về \""
                    + room.getTopic() + "\" để mình hỗ trợ ngay nhé.";
        }
        if (containsAny(normalized, "cam on", "thank", "ok roi", "duoc roi", "da hieu")) {
            return "Rất vui được hỗ trợ bạn! Nếu bạn còn thắc mắc nào khác về \""
                    + room.getTopic() + "\", cứ nhắn tiếp hoặc chờ nhân viên CSKH xác nhận thêm nhé.";
        }

        // 3. Order / Delivery tracking
        if (containsAny(normalized,
                "don hang", "don cau", "don cua", "toi dau", "den dau", "bao gio giao",
                "khi nao giao", "van chuyen", "ship", "giao hang", "trang thai don", "ma don")) {
            if (orderCode != null) {
                return "Mình đã ghi nhận mã đơn " + orderCode + ". Hiện mình chưa kết nối trực tiếp kho vận nên đã chuyển yêu cầu kiểm tra lộ trình đơn "
                        + orderCode + " sang nhân viên CSKH để tra cứu chính xác và phản hồi bạn ngay.";
            }
            return "Để kiểm tra chính xác đơn hàng đang tới đâu, bạn vui lòng cung cấp giúp mình **mã đơn hàng** (ví dụ: #DH01) hoặc SĐT đặt hàng nhé.";
        }

        // 4. Payment & Refund
        if (containsAny(normalized,
                "thanh toan", "hoan tien", "tru tien", "chuyen khoan", "momo",
                "vnpay", "zalopay", "the ngan hang", "loi thanh toan", "bi tru")) {
            return "Về vấn đề thanh toán/hoàn tiền, bạn vui lòng cung cấp **mã đơn hàng hoặc mã giao dịch** và phương thức đã dùng (MoMo, VNPay, thẻ...). "
                    + "Nếu giao dịch bị trừ tiền nhưng chưa lên đơn, hệ thống thường đối soát và hoàn tiền trong 1–3 ngày làm việc.";
        }

        // 5. Return / Exchange / Warranty
        if (containsAny(normalized, "doi tra", "tra hang", "bao hanh", "hu hong", "sai mau", "thieu hang")) {
            return "Để hỗ trợ đổi trả hoặc bảo hành nhanh nhất, bạn vui lòng cho biết **mã đơn hàng** và **tình trạng sản phẩm nhận được** (thiếu món, lỗi kỹ thuật hay sai mẫu) nhé.";
        }

        // 6. Technical / Account issues
        if (containsAny(normalized,
                "dang nhap", "mat khau", "quen mat khau", "otp", "khong vao duoc",
                "bi loi", "loi he thong", "crash", "lag", "tai khoan")) {
            return "Để xử lý lỗi kỹ thuật này, bạn vui lòng cho mình biết **thao tác bạn đang thực hiện** và **thông báo lỗi hiển thị trên màn hình** (kèm thiết bị đang dùng nếu có) nhé.";
        }

        // 7. Product consultation
        if (containsAny(normalized, "tu van", "san pham", "gia bao nhieu", "con hang", "thong so", "size", "mau sac")) {
            return "Bạn đang quan tâm đến **tên hoặc mã sản phẩm** nào ạ? Bạn nhắn rõ nhu cầu sử dụng để mình tư vấn đúng sản phẩm phù hợp nhất nhé.";
        }

        // 8. Topic-anchored fallback (never off-topic)
        if (topicNorm.contains("don hang")) {
            return "Mình đã tiếp nhận câu hỏi của bạn về chủ đề \"" + room.getTopic()
                    + "\". Bạn vui lòng gửi kèm **mã đơn hàng** và mô tả ngắn vấn đề (giao chậm, đổi địa chỉ, kiểm tra trạng thái...) để mình hỗ trợ chính xác nhé.";
        }
        if (topicNorm.contains("thanh toan")) {
            return "Mình đã tiếp nhận yêu cầu về \"" + room.getTopic()
                    + "\". Bạn vui lòng cung cấp **mã giao dịch hoặc mã đơn hàng** để nhân viên CSKH kiểm tra nhanh nhất cho bạn.";
        }

        return "Mình đã ghi nhận nội dung bạn gửi thuộc chủ đề \"" + room.getTopic()
                + "\". Bạn có thể nói rõ hơn thông tin chi tiết (mã đơn/lỗi gặp phải) để mình và nhân viên CSKH hỗ trợ đúng trọng tâm nhé.";
    }

    private String extractOrderCode(String text) {
        Matcher matcher = ORDER_CODE_PATTERN.matcher(text);
        if (matcher.find()) {
            return matcher.group(1).toUpperCase(Locale.ROOT);
        }
        return null;
    }

    private boolean isShortGreeting(String normalized) {
        return normalized.equals("xin chao")
                || normalized.equals("chao")
                || normalized.equals("chao ban")
                || normalized.equals("hello")
                || normalized.equals("hi")
                || normalized.equals("alo");
    }

    private boolean containsAny(String text, String... keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private String normalizeVietnamese(String input) {
        if (input == null) return "";
        String lower = input.toLowerCase(Locale.ROOT).trim()
                .replace('đ', 'd');
        String decomposed = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return decomposed.replaceAll("\\p{InCombiningDiacriticalMarks}+", "");
    }
}
