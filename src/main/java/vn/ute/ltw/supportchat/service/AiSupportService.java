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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI Customer Support Assistant with:
 * - Multi-turn conversation context memory
 * - Verified Order & Policy Knowledge Base lookup before answering
 * - Strict on-topic grounding & off-topic rejection
 * - Optional Gemini API integration with grounded context injection
 */
@Service
public class AiSupportService {

    private static final Logger log = LoggerFactory.getLogger(AiSupportService.class);
    private static final Pattern ORDER_CODE_PATTERN = Pattern.compile("(?i)\\b(?:#?(?:DH|ORD|OD)[A-Z0-9]{2,10}|#\\d{3,10})\\b");

    /**
     * Built-in verified order records for demonstration & lookup verification.
     */
    private static final Map<String, OrderRecord> ORDER_DATABASE = new LinkedHashMap<>();

    static {
        ORDER_DATABASE.put("DH01", new OrderRecord("DH01", "Đang giao hàng (đã rời kho phân loại TP.HCM)", "Dự kiến giao trong hôm nay trước 18:00", "290.000đ (Đã thanh toán)"));
        ORDER_DATABASE.put("DH02", new OrderRecord("DH02", "Chờ xác nhận & đóng gói tại kho", "Dự kiến giao trong 1–2 ngày tới", "450.000đ (COD)"));
        ORDER_DATABASE.put("DH03", new OrderRecord("DH03", "Đã giao thành công", "Đã ký nhận lúc 09:40 ngày 20/12/2026", "620.000đ (VNPay)"));
        ORDER_DATABASE.put("DH2026", new OrderRecord("DH2026", "Đang xử lý hoàn tiền", "Đã duyệt hoàn tiền, dự kiến về tài khoản trong 1–3 ngày làm việc", "350.000đ (MoMo)"));
    }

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
        factory.setReadTimeout(Duration.ofSeconds(12));
        this.restClient = RestClient.builder()
                .baseUrl("https://generativelanguage.googleapis.com")
                .requestFactory(factory)
                .build();
    }

    public boolean isAiEnabled() {
        return aiEnabled;
    }

    public boolean isUsingExternalLlm() {
        return !geminiApiKey.isEmpty();
    }

    public String generateReply(SupportRoom room, List<ChatMessage> recentMessages, String latestCustomerMessage) {
        if (!aiEnabled) {
            return null;
        }
        String cleanQuestion = latestCustomerMessage != null ? latestCustomerMessage.trim() : "";
        if (cleanQuestion.isEmpty()) {
            return null;
        }

        // Step 1: Extract entities & look up verified facts before generating response
        String orderCode = extractOrderCode(cleanQuestion);
        if (orderCode == null) {
            orderCode = findOrderCodeInHistory(recentMessages);
        }
        OrderRecord matchedOrder = orderCode != null ? ORDER_DATABASE.get(orderCode) : null;

        if (!geminiApiKey.isEmpty()) {
            String geminiReply = callGeminiApi(room, recentMessages, cleanQuestion, orderCode, matchedOrder);
            if (geminiReply != null && !geminiReply.isBlank()) {
                return geminiReply.trim();
            }
        }

        return generateReasonedLocalReply(room, recentMessages, cleanQuestion, orderCode, matchedOrder);
    }

    private String callGeminiApi(
            SupportRoom room,
            List<ChatMessage> recentMessages,
            String latestCustomerMessage,
            String orderCode,
            OrderRecord matchedOrder) {
        try {
            String verifiedFacts = buildVerifiedFactsContext(orderCode, matchedOrder);
            String systemPrompt = """
                    Bạn là Trợ lý AI Chăm sóc Khách hàng (CSKH) chuyên nghiệp.
                    QUY TẮC BẮT BUỘC:
                    1. Hãy phân tích kỹ câu hỏi của khách hàng, đối chiếu với DỮ LIỆU ĐÃ XÁC MINH và lịch sử hội thoại trước khi trả lời.
                    2. Chỉ trả lời ĐÚNG TRỌNG TÂM câu hỏi hiện tại và bám sát chủ đề phiên hỗ trợ: "%s".
                    3. Trả lời ngắn gọn, rõ ràng (2-4 câu) bằng tiếng Việt lịch sự. Không lan man.
                    4. TUYỆT ĐỐI KHÔNG bịa đặt thông tin không có trong DỮ LIỆU ĐÃ XÁC MINH. Nếu không có dữ liệu đơn hàng cụ thể, hãy nói rõ cần nhân viên CSKH kiểm tra hoặc hỏi mã đơn hàng.
                    5. Nếu câu hỏi KHÔNG liên quan đến hỗ trợ khách hàng/dịch vụ (lạc đề như hỏi toán, lập trình, thời tiết, chuyện phiếm...), hãy từ chối lịch sự trong 1 câu và mời khách quay lại chủ đề "%s".

                    DỮ LIỆU ĐÃ XÁC MINH:
                    %s
                    """.formatted(room.getTopic(), room.getTopic(), verifiedFacts);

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
                    + "\nCâu hỏi mới nhất của khách hàng: " + latestCustomerMessage;

            Map<String, Object> body = Map.of(
                    "systemInstruction", Map.of("parts", List.of(Map.of("text", systemPrompt))),
                    "contents", List.of(Map.of("role", "user", "parts", List.of(Map.of("text", userContent)))),
                    "generationConfig", Map.of(
                            "temperature", 0.2,
                            "maxOutputTokens", 260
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
            log.warn("Gemini API call failed, falling back to local reasoning engine: {}", ex.getMessage());
            return null;
        }
    }

    private String buildVerifiedFactsContext(String orderCode, OrderRecord matchedOrder) {
        StringBuilder sb = new StringBuilder();
        sb.append("- Chính sách giao hàng: Nội thành 1–2 ngày (phí 20.000đ, miễn phí đơn từ 300.000đ); ngoại thành 2–4 ngày.\n");
        sb.append("- Chính sách đổi trả & hoàn tiền: Đổi trả trong 7 ngày nếu lỗi kỹ thuật/giao sai; hoàn tiền qua MoMo/VNPay/Ngân hàng trong 1–3 ngày làm việc.\n");
        sb.append("- Phương thức thanh toán hỗ trợ: COD, chuyển khoản ngân hàng, MoMo, VNPay, thẻ nội địa/quốc tế.\n");
        if (matchedOrder != null) {
            sb.append("- Kết quả tra cứu mã đơn ").append(matchedOrder.code()).append(": ")
                    .append("Trạng thái = ").append(matchedOrder.status())
                    .append("; Thời gian = ").append(matchedOrder.eta())
                    .append("; Giá trị = ").append(matchedOrder.amount()).append(".\n");
        } else if (orderCode != null) {
            sb.append("- Kết quả tra cứu mã đơn ").append(orderCode).append(": Chưa tìm thấy trong hệ thống tra cứu nhanh, cần nhân viên CSKH kiểm tra thêm.\n");
        } else {
            sb.append("- Khách hàng chưa cung cấp mã đơn hàng (ví dụ mã mẫu trong hệ thống: DH01, DH02, DH03, DH2026).\n");
        }
        return sb.toString();
    }

    /**
     * Context-aware Vietnamese CSKH reasoning & knowledge lookup engine.
     */
    String generateReasonedLocalReply(
            SupportRoom room,
            List<ChatMessage> recentMessages,
            String rawMessage,
            String orderCode,
            OrderRecord matchedOrder) {

        String normalized = normalizeVietnamese(rawMessage);
        String topicNorm = normalizeVietnamese(room.getTopic());

        // 1. Off-topic guard
        if (containsAny(normalized,
                "thoi tiet", "giai toan", "phuong trinh", "viet code", "lap trinh",
                "ke chuyen", "truyen cuoi", "bong da", "xo so", "nau an", "bai hat",
                "chung khoan", "gia vang", "tu vi")) {
            return "Mình là Trợ lý AI hỗ trợ khách hàng nên chỉ giải đáp các vấn đề thuộc chủ đề \""
                    + room.getTopic() + "\". Bạn vui lòng cho mình biết thông tin cần hỗ trợ về dịch vụ nhé!";
        }

        // 2. Short greeting / closing thanks
        if (isShortGreeting(normalized)) {
            return "Chào " + room.getCustomerName() + ", mình là Trợ lý AI CSKH. Bạn vui lòng nêu cụ thể câu hỏi về \""
                    + room.getTopic() + "\" để mình kiểm tra và hỗ trợ ngay nhé.";
        }
        if (containsAny(normalized, "cam on", "thank", "ok roi", "duoc roi", "da hieu", "tuyet voi")) {
            return "Rất vui được hỗ trợ bạn! Nếu bạn còn cần kiểm tra thêm thông tin nào khác về \""
                    + room.getTopic() + "\", cứ nhắn tiếp nhé.";
        }

        // 3. Direct Order Lookup (either mentioned now or resolved from multi-turn context)
        if (matchedOrder != null) {
            return "Mình đã kiểm tra mã đơn #" + matchedOrder.code() + " trên hệ thống:\n"
                    + "• Trạng thái: " + matchedOrder.status() + "\n"
                    + "• Thời gian: " + matchedOrder.eta() + "\n"
                    + "• Giá trị: " + matchedOrder.amount() + "\n"
                    + "Nếu cần hỗ trợ thêm về đơn này, bạn nhắn mình hoặc chờ nhân viên CSKH xác nhận thêm nhé.";
        }

        // If user just provided an order code that isn't in sample DB
        if (orderCode != null) {
            return "Mình đã kiểm tra mã đơn #" + orderCode + " nhưng mã này chưa có trong bộ dữ liệu tra cứu nhanh. "
                    + "Mình đã chuyển mã đơn #" + orderCode + " lên hàng đợi để nhân viên CSKH kiểm tra chi tiết và phản hồi bạn ngay.";
        }

        // 4. Order / Delivery intent without order code
        if (containsAny(normalized,
                "don hang", "don cau", "don cua", "toi dau", "den dau", "bao gio giao",
                "khi nao giao", "van chuyen", "ship", "giao hang", "trang thai don", "ma don", "huy don")) {
            if (containsAny(normalized, "phi ship", "phi giao", "bao nhieu ngay", "mat bao lau")) {
                return "Theo chính sách giao hàng: đơn nội thành giao trong 1–2 ngày (phí 20.000đ, miễn phí cho đơn từ 300.000đ), "
                        + "ngoại thành từ 2–4 ngày làm việc. Bạn cần kiểm tra cụ thể đơn nào thì gửi giúp mình mã đơn nhé.";
            }
            if (containsAny(normalized, "huy don", "doi dia chi", "sua don")) {
                return "Bạn có thể hủy hoặc đổi địa chỉ khi đơn đang ở trạng thái \"Chờ xác nhận\". "
                        + "Bạn vui lòng gửi **mã đơn hàng** (ví dụ: #DH01 hoặc #DH02) để mình kiểm tra trạng thái hiện tại ngay nhé.";
            }
            return "Để kiểm tra chính xác đơn hàng đang tới đâu, bạn vui lòng gửi giúp mình **mã đơn hàng** (ví dụ: #DH01, #DH02, #DH03) nhé.";
        }

        // 5. Payment & Refund
        if (containsAny(normalized,
                "thanh toan", "hoan tien", "tru tien", "chuyen khoan", "momo",
                "vnpay", "zalopay", "the ngan hang", "loi thanh toan", "bi tru", "phuong thuc")) {
            if (containsAny(normalized, "hoan tien", "bao lau nhan", "mat may ngay")) {
                return "Sau khi yêu cầu hoàn tiền được duyệt, tiền sẽ về lại ví MoMo/VNPay/thẻ ngân hàng trong **1–3 ngày làm việc**. "
                        + "Bạn vui lòng gửi **mã đơn hàng** (ví dụ: #DH2026) để mình kiểm tra tiến độ hoàn tiền nhé.";
            }
            return "Hệ thống hỗ trợ thanh toán qua COD, chuyển khoản ngân hàng, MoMo, VNPay và thẻ. "
                    + "Nếu bạn gặp lỗi bị trừ tiền nhưng chưa lên đơn, vui lòng gửi **mã đơn hoặc mã giao dịch** để mình kiểm tra đối soát ngay.";
        }

        // 6. Return / Exchange / Warranty
        if (containsAny(normalized, "doi tra", "tra hang", "bao hanh", "hu hong", "sai mau", "thieu hang", "bi vo")) {
            return "Chính sách hỗ trợ **đổi trả miễn phí trong 7 ngày** nếu sản phẩm lỗi kỹ thuật, hư hỏng khi vận chuyển hoặc giao sai mẫu. "
                    + "Bạn vui lòng gửi **mã đơn hàng** và mô tả tình trạng sản phẩm để mình ghi nhận cho nhân viên CSKH xử lý ngay.";
        }

        // 7. Technical / Account issues
        if (containsAny(normalized,
                "dang nhap", "mat khau", "quen mat khau", "otp", "khong vao duoc",
                "bi loi", "loi he thong", "crash", "lag", "tai khoan", "khoa tai khoan")) {
            if (normalized.contains("otp")) {
                return "Nếu chưa nhận được mã OTP, bạn hãy kiểm tra mục tin nhắn rác/spam hoặc chờ 60 giây rồi bấm gửi lại. "
                        + "Nếu vẫn không nhận được, bạn gửi giúp mình **SĐT/Email đăng ký** để nhân viên kỹ thuật kiểm tra nhé.";
            }
            return "Để xử lý lỗi kỹ thuật này, bạn vui lòng cho biết **thao tác bạn đang thực hiện** và **thông báo lỗi hiển thị trên màn hình** nhé.";
        }

        // 8. Product consultation
        if (containsAny(normalized, "tu van", "san pham", "gia bao nhieu", "con hang", "thong so", "size", "mau sac")) {
            return "Bạn đang quan tâm đến **tên hoặc mã sản phẩm** nào và nhu cầu sử dụng ra sao ạ? "
                    + "Bạn nhắn cụ thể để mình tư vấn đúng mẫu phù hợp nhé.";
        }

        // 9. Multi-turn context check: if previous AI message asked for order code and user sent a short unclear reply
        if (wasLastAiAskingForOrderCode(recentMessages)) {
            return "Mình chưa nhận diện được mã đơn hàng hợp lệ trong tin nhắn vừa rồi. "
                    + "Bạn vui lòng nhập mã đơn theo dạng **#DH01** hoặc **DH02** để mình tra cứu giúp bạn nhé.";
        }

        // 10. Topic-anchored fallback
        if (topicNorm.contains("don hang")) {
            return "Mình đã tiếp nhận câu hỏi thuộc chủ đề \"" + room.getTopic()
                    + "\". Bạn vui lòng gửi kèm **mã đơn hàng** (ví dụ: #DH01) hoặc nêu rõ vấn đề (chậm giao, hủy đơn, đổi địa chỉ) để mình kiểm tra ngay nhé.";
        }
        if (topicNorm.contains("thanh toan")) {
            return "Mình đã tiếp nhận yêu cầu về \"" + room.getTopic()
                    + "\". Bạn vui lòng cung cấp **mã giao dịch hoặc mã đơn hàng** để mình kiểm tra và hỗ trợ đúng trọng tâm nhé.";
        }

        return "Mình đã ghi nhận nội dung thuộc chủ đề \"" + room.getTopic()
                + "\". Bạn vui lòng nói rõ hơn thông tin chi tiết (mã đơn hàng, mã giao dịch hoặc lỗi cụ thể) để mình kiểm tra và trả lời chính xác nhất nhé.";
    }

    private String findOrderCodeInHistory(List<ChatMessage> recentMessages) {
        if (recentMessages == null) return null;
        for (int i = recentMessages.size() - 1; i >= 0; i--) {
            ChatMessage msg = recentMessages.get(i);
            if (msg.getSenderRole() == SenderRole.CUSTOMER) {
                String found = extractOrderCode(msg.getContent());
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private boolean wasLastAiAskingForOrderCode(List<ChatMessage> recentMessages) {
        if (recentMessages == null) return false;
        for (int i = recentMessages.size() - 1; i >= 0; i--) {
            ChatMessage msg = recentMessages.get(i);
            if (msg.getSenderRole() == SenderRole.AI) {
                String norm = normalizeVietnamese(msg.getContent());
                return norm.contains("ma don hang");
            }
        }
        return false;
    }

    private String extractOrderCode(String text) {
        if (text == null) return null;
        Matcher matcher = ORDER_CODE_PATTERN.matcher(text);
        if (matcher.find()) {
            String raw = matcher.group().toUpperCase(Locale.ROOT);
            return raw.startsWith("#") ? raw.substring(1) : raw;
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

    public record OrderRecord(String code, String status, String eta, String amount) {
    }
}
