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
 * AI Customer Support Assistant trained with Customer Psychology awareness:
 * - Detects emotional & psychological state (ANXIOUS, FRUSTRATED, URGENT, HESITANT, POSITIVE, NEUTRAL)
 * - Adapts tone: reassurance for anxious buyers, no-excuse apology for frustrated users,
 *   ultra-concise priority action for urgent users, and low-risk guidance for hesitant buyers
 * - Multi-turn conversation memory & order-attribute follow-up reasoning
 * - Verified Order & Policy Knowledge Base lookup before answering
 * - Strict on-topic grounding & off-topic rejection
 */
@Service
public class AiSupportService {

    private static final Logger log = LoggerFactory.getLogger(AiSupportService.class);
    private static final Pattern ORDER_CODE_PATTERN = Pattern.compile("(?i)\\b(?:#?(?:DH|ORD|OD)[A-Z0-9]{2,10}|#\\d{3,10})\\b");

    private static final Map<String, OrderRecord> ORDER_DATABASE = new LinkedHashMap<>();

    static {
        ORDER_DATABASE.put("DH01", new OrderRecord(
                "DH01",
                "Đang giao hàng (đã rời kho phân loại TP.HCM)",
                "Dự kiến giao trong hôm nay trước 18:00",
                "290.000đ (Đã thanh toán)",
                false
        ));
        ORDER_DATABASE.put("DH02", new OrderRecord(
                "DH02",
                "Chờ xác nhận & đóng gói tại kho",
                "Dự kiến giao trong 1–2 ngày tới",
                "450.000đ (COD - Thanh toán khi nhận hàng)",
                true
        ));
        ORDER_DATABASE.put("DH03", new OrderRecord(
                "DH03",
                "Đã giao thành công",
                "Đã ký nhận lúc 09:40 ngày 20/12/2026",
                "620.000đ (VNPay - Đã thanh toán)",
                false
        ));
        ORDER_DATABASE.put("DH2026", new OrderRecord(
                "DH2026",
                "Đang xử lý hoàn tiền",
                "Đã duyệt hoàn tiền, dự kiến về tài khoản trong 1–3 ngày làm việc",
                "350.000đ (MoMo - Hoàn về ví)",
                false
        ));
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

    public CustomerPsychology detectPsychology(String rawMessage) {
        String norm = normalizeVietnamese(rawMessage);
        if (containsAny(norm,
                "so mat tien", "lua dao", "bi hack", "mat tai khoan", "chuyen nham",
                "lo qua", "an toan khong", "co mat tien khong", "khong thay tien ve", "hoang qua")) {
            return CustomerPsychology.ANXIOUS;
        }
        if (containsAny(norm,
                "lau qua", "buc minh", "te qua", "chan qua", "kho chiu", "mat thoi gian",
                "sao mai", "chua thay", "cham qua", "khong hai long", "that vong", "lam an kieu gi", "cho hoai")) {
            return CustomerPsychology.FRUSTRATED;
        }
        if (containsAny(norm,
                "gap", "can ngay", "nhanh giup", "lien", "ngay lap tuc",
                "tang sinh nhat", "sap di", "khong kip")) {
            return CustomerPsychology.URGENT;
        }
        if (containsAny(norm,
                "chua biet", "phan van", "nen chon", "khong ranh", "huong dan",
                "lan dau", "so khong vua", "so khong hop", "tu van giup")) {
            return CustomerPsychology.HESITANT;
        }
        if (containsAny(norm, "cam on", "thank", "ok roi", "duoc roi", "da hieu", "tuyet voi", "hai long", "tot qua")) {
            return CustomerPsychology.POSITIVE;
        }
        return CustomerPsychology.NEUTRAL;
    }

    public boolean needsPriorityAttention(String rawMessage) {
        CustomerPsychology psych = detectPsychology(rawMessage);
        return psych == CustomerPsychology.ANXIOUS
                || psych == CustomerPsychology.FRUSTRATED
                || psych == CustomerPsychology.URGENT
                || containsAny(normalizeVietnamese(rawMessage), "gap nhan vien", "nhan vien that", "nguoi that");
    }

    public String generateReply(SupportRoom room, List<ChatMessage> recentMessages, String latestCustomerMessage) {
        if (!aiEnabled) {
            return null;
        }
        String cleanQuestion = latestCustomerMessage != null ? latestCustomerMessage.trim() : "";
        if (cleanQuestion.isEmpty()) {
            return null;
        }

        CustomerPsychology psychology = detectPsychology(cleanQuestion);
        String currentOrderCode = extractOrderCode(cleanQuestion);
        String resolvedOrderCode = currentOrderCode != null ? currentOrderCode : findOrderCodeInHistory(recentMessages);
        OrderRecord matchedOrder = resolvedOrderCode != null ? ORDER_DATABASE.get(resolvedOrderCode) : null;

        if (!geminiApiKey.isEmpty()) {
            String geminiReply = callGeminiApi(room, recentMessages, cleanQuestion, psychology, resolvedOrderCode, matchedOrder);
            if (geminiReply != null && !geminiReply.isBlank()) {
                return geminiReply.trim();
            }
        }

        return generateReasonedLocalReply(room, recentMessages, cleanQuestion, psychology, currentOrderCode, matchedOrder);
    }

    private String callGeminiApi(
            SupportRoom room,
            List<ChatMessage> recentMessages,
            String latestCustomerMessage,
            CustomerPsychology psychology,
            String orderCode,
            OrderRecord matchedOrder) {
        try {
            String verifiedFacts = buildVerifiedFactsContext(orderCode, matchedOrder);
            String psychGuidance = switch (psychology) {
                case ANXIOUS -> "Khách hàng đang LO LẮNG về tiền/tài khoản: hãy TRẤN AN ngay lập tức, khẳng định quyền lợi được bảo vệ, rồi mới hướng dẫn bước kiểm tra.";
                case FRUSTRATED -> "Khách hàng đang BỨC XÚC/THẤT VỌNG: hãy XIN LỖI chân thành không vòng vo, đồng cảm, rồi đưa ngay phương án xử lý.";
                case URGENT -> "Khách hàng đang RẤT GẤP: trả lời cực kỳ ngắn gọn, đi thẳng vào giải pháp và xác nhận ưu tiên xử lý.";
                case HESITANT -> "Khách hàng đang PHÂN VÂN/LO SỢ RỦI RO: tư vấn nhẹ nhàng, nhấn mạnh chính sách đổi trả 7 ngày/COD để khách yên tâm.";
                case POSITIVE -> "Khách hàng đang HÀI LÒNG: phản hồi ấm áp, trân trọng và mời đánh giá khi kết thúc.";
                case NEUTRAL -> "Giữ giọng điệu thân thiện, chuyên nghiệp, đi thẳng vào trọng tâm.";
            };

            String systemPrompt = """
                    Bạn là Trợ lý AI Chăm sóc Khách hàng (CSKH) am hiểu tâm lý khách hàng.
                    TÂM LÝ KHÁCH HÀNG HIỆN TẠI: %s — %s

                    QUY TẮC BẮT BUỘC:
                    1. Chỉ trả lời ĐÚNG TRỌNG TÂM câu hỏi hiện tại và bám sát chủ đề phiên hỗ trợ: "%s".
                    2. Trả lời ngắn gọn, rõ ràng (2-4 câu) bằng tiếng Việt tự nhiên, tạo cảm giác được lắng nghe và tôn trọng.
                    3. TUYỆT ĐỐI KHÔNG bịa đặt thông tin không có trong DỮ LIỆU ĐÃ XÁC MINH.
                    4. Nếu câu hỏi lạc đề (toán, lập trình, thời tiết, chuyện phiếm...), hãy từ chối lịch sự trong 1 câu và mời khách quay lại chủ đề "%s".

                    DỮ LIỆU ĐÃ XÁC MINH:
                    %s
                    """.formatted(psychology.name(), psychGuidance, room.getTopic(), room.getTopic(), verifiedFacts);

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
                            "maxOutputTokens", 280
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
        sb.append("- Giao hàng: Nội thành 1–2 ngày (phí 20.000đ, miễn phí đơn từ 300.000đ); ngoại thành 2–4 ngày.\n");
        sb.append("- Đổi trả & Bảo hành: Đổi trả miễn phí trong 7 ngày nếu lỗi/giao sai; bảo hành chính hãng 12 tháng; thiếu/sai hàng được gửi bù trong 24h.\n");
        sb.append("- Thanh toán & Hoàn tiền: Hỗ trợ COD, chuyển khoản, MoMo, VNPay, thẻ. Hoàn tiền trong 1–3 ngày làm việc.\n");
        sb.append("- Hóa đơn VAT & Voucher: Hỗ trợ xuất hóa đơn điện tử VAT trong 24h và áp dụng 1 mã giảm giá/đơn.\n");
        if (matchedOrder != null) {
            sb.append("- Tra cứu đơn ").append(matchedOrder.code()).append(": ")
                    .append("Trạng thái = ").append(matchedOrder.status())
                    .append("; Thời gian = ").append(matchedOrder.eta())
                    .append("; Giá trị = ").append(matchedOrder.amount())
                    .append("; Cho phép hủy/đổi địa chỉ = ").append(matchedOrder.cancellable() ? "Có" : "Không (cần CSKH hỗ trợ)")
                    .append(".\n");
        } else if (orderCode != null) {
            sb.append("- Tra cứu đơn ").append(orderCode).append(": Chưa có trong kho tra cứu nhanh, cần nhân viên CSKH kiểm tra thêm.\n");
        }
        return sb.toString();
    }

    /**
     * Customer-psychology-aware Vietnamese CSKH reasoning & knowledge lookup engine.
     */
    String generateReasonedLocalReply(
            SupportRoom room,
            List<ChatMessage> recentMessages,
            String rawMessage,
            CustomerPsychology psychology,
            String currentOrderCode,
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

        // 2. Explicit request for human agent handoff
        if (containsAny(normalized,
                "gap nhan vien", "nhan vien that", "nguoi that", "chuyen nhan vien",
                "noi chuyen voi nhan vien", "ho tro vien")) {
            return "Dạ vâng, mình đã đánh dấu **ưu tiên** phiên hỗ trợ của " + room.getCustomerName()
                    + " để nhân viên CSKH trực tiếp tiếp nhận và trao đổi với bạn ngay trong giây lát nhé!";
        }

        // 3. Psychology-tailored opening prefix
        String psychPrefix = switch (psychology) {
            case ANXIOUS -> room.getCustomerName() + " hoàn toàn yên tâm nhé, mọi giao dịch và quyền lợi của bạn đều được hệ thống bảo vệ và đối soát minh bạch. ";
            case FRUSTRATED -> "Thành thật xin lỗi " + room.getCustomerName() + " vì trải nghiệm chưa trọn vẹn này! Mình hiểu bạn đang rất sốt ruột và xin phép xử lý ưu tiên ngay cho bạn. ";
            case URGENT -> "Mình đã ghi nhận yêu cầu **khẩn** của " + room.getCustomerName() + " và ưu tiên xử lý nhanh nhất. ";
            case HESITANT -> "Bạn đừng ngại nhé, mình sẽ giải đáp rõ ràng để bạn chọn đúng nhu cầu (và shop luôn hỗ trợ đổi trả miễn phí trong 7 ngày nếu chưa phù hợp). ";
            default -> "";
        };

        // 4. Short greeting / positive closing
        if (isShortGreeting(normalized)) {
            return "Chào " + room.getCustomerName() + ", mình là Trợ lý AI CSKH. Bạn vui lòng cho biết câu hỏi về \""
                    + room.getTopic() + "\" để mình kiểm tra và hỗ trợ bạn ngay nhé!";
        }
        if (psychology == CustomerPsychology.POSITIVE) {
            return "Cảm ơn " + room.getCustomerName() + " đã tin tưởng dịch vụ! Rất vui vì đã hỗ trợ được bạn. "
                    + "Nếu không còn vướng mắc nào khác, bạn có thể bấm **Kết thúc** và để lại đánh giá sao giúp mình nhé!";
        }

        // 5. Order-attribute follow-up & direct lookup (skip if user is reporting a payment error/double-charge)
        boolean isPaymentIssue = containsAny(normalized, "tru 2 lan", "tru hai lan", "chua len don", "mat tien", "chuyen nham", "bi tru", "hoan tien");
        if (matchedOrder != null && !isPaymentIssue) {
            if (currentOrderCode == null) {
                if (containsAny(normalized, "huy", "doi dia chi", "sua don")) {
                    return psychPrefix + (matchedOrder.cancellable()
                            ? "Đơn #" + matchedOrder.code() + " hiện đang ở trạng thái \"" + matchedOrder.status()
                                + "\" nên vẫn hỗ trợ hủy hoặc đổi địa chỉ được ạ. Bạn nhắn rõ địa chỉ mới hoặc xác nhận hủy để nhân viên CSKH thao tác ngay nhé!"
                            : "Đơn #" + matchedOrder.code() + " hiện ở trạng thái \"" + matchedOrder.status()
                                + "\" nên không tự hủy trên hệ thống được ạ. Mình đã chuyển yêu cầu sang nhân viên CSKH để hỗ trợ xử lý linh hoạt cho bạn.");
                }
                if (containsAny(normalized, "bao nhieu tien", "gia bao nhieu", "da thanh toan chua", "hinh thuc thanh toan", "cod")) {
                    return psychPrefix + "Đơn #" + matchedOrder.code() + " có giá trị & hình thức thanh toán: **"
                            + matchedOrder.amount() + "**. Bạn cần hỗ trợ thêm về hóa đơn hay hoàn tiền cho đơn này không ạ?";
                }
                if (containsAny(normalized, "khi nao", "bao gio", "may gio", "thoi gian", "toi chua", "giao chua")) {
                    return psychPrefix + "Thông tin thời gian dự kiến của đơn #" + matchedOrder.code() + " là: **"
                            + matchedOrder.eta() + "** (trạng thái hiện tại: " + matchedOrder.status() + ").";
                }
            }
            return psychPrefix + "Mình đã kiểm tra đơn #" + matchedOrder.code() + " trên hệ thống:\n"
                    + "• Trạng thái: " + matchedOrder.status() + "\n"
                    + "• Thời gian: " + matchedOrder.eta() + "\n"
                    + "• Giá trị: " + matchedOrder.amount() + "\n"
                    + "Bạn có cần kiểm tra thêm hoặc điều chỉnh gì cho đơn này không ạ?";
        }

        if (currentOrderCode != null) {
            return psychPrefix + "Mình đã tra cứu mã đơn #" + currentOrderCode
                    + " nhưng mã này chưa hiển thị trên kho tra cứu nhanh. Mình đã ưu tiên chuyển mã #"
                    + currentOrderCode + " cho nhân viên CSKH kiểm tra trực tiếp và phản hồi bạn ngay nhé!";
        }

        // 6. Order / Delivery / Cancel intent without code
        if (containsAny(normalized,
                "don hang", "don cau", "don cua", "toi dau", "den dau", "bao gio giao",
                "khi nao giao", "van chuyen", "ship", "giao hang", "trang thai don", "ma don", "huy don", "doi dia chi")) {
            if (containsAny(normalized, "phi ship", "phi giao", "bao nhieu ngay", "mat bao lau")) {
                return psychPrefix + "Về vận chuyển: đơn nội thành giao trong **1–2 ngày** (phí 20.000đ, miễn phí đơn từ 300.000đ), "
                        + "ngoại thành **2–4 ngày** làm việc. Nếu bạn muốn kiểm tra một đơn cụ thể, gửi giúp mình mã đơn (ví dụ #DH01) nhé!";
            }
            if (containsAny(normalized, "huy don", "doi dia chi", "sua don")) {
                return psychPrefix + "Đơn hàng ở trạng thái \"Chờ xác nhận\" sẽ hỗ trợ hủy hoặc đổi địa chỉ ngay. "
                        + "Bạn gửi giúp mình **mã đơn hàng** (ví dụ: #DH01, #DH02) để mình kiểm tra điều kiện xử lý cho bạn nhé.";
            }
            return psychPrefix + "Để mình kiểm tra chính xác đơn hàng đang tới đâu, bạn vui lòng gửi giúp mình **mã đơn hàng** (ví dụ: #DH01, #DH02, #DH03) nhé!";
        }

        // 7. Payment, Refund, Invoice & Voucher
        if (containsAny(normalized,
                "thanh toan", "hoan tien", "tru tien", "chuyen khoan", "momo",
                "vnpay", "zalopay", "the ngan hang", "loi thanh toan", "bi tru", "phuong thuc", "mat tien")) {
            if (containsAny(normalized, "hoan tien", "bao lau nhan", "mat may ngay", "khong thay tien ve")) {
                return psychPrefix + "Tiền hoàn sau khi duyệt sẽ về lại ví MoMo/VNPay hoặc tài khoản ngân hàng trong **1–3 ngày làm việc**. "
                        + "Bạn gửi giúp mình **mã đơn hàng** (ví dụ: #DH2026) để mình kiểm tra tiến độ hoàn tiền ngay nhé.";
            }
            if (containsAny(normalized, "tru 2 lan", "tru hai lan", "chua len don", "mat tien", "chuyen nham")) {
                return psychPrefix + "Nếu giao dịch bị trừ tiền nhưng chưa lên đơn hoặc trừ 2 lần, tiền không bị mất mà hệ thống sẽ đối soát hoàn lại trong **1–3 ngày làm việc**. "
                        + "Bạn gửi giúp mình **mã giao dịch hoặc SĐT đặt hàng** để nhân viên ưu tiên kiểm tra ngay nhé!";
            }
            return psychPrefix + "Hệ thống hỗ trợ thanh toán COD (nhận hàng mới trả tiền), chuyển khoản, MoMo, VNPay và thẻ ngân hàng. "
                    + "Bạn đang gặp vướng mắc ở bước thanh toán nào hay cần kiểm tra mã giao dịch nào ạ?";
        }

        if (containsAny(normalized, "hoa don", "vat", "xuat hoa don")) {
            return "Shop có hỗ trợ xuất **hóa đơn điện tử VAT** trong vòng 24h sau khi đơn giao thành công. "
                    + "Bạn vui lòng gửi **mã đơn hàng + tên công ty, MST và email nhận hóa đơn** nhé!";
        }

        if (containsAny(normalized, "ma giam gia", "voucher", "khuyen mai", "uu dai", "freeship")) {
            return "Mỗi đơn hàng áp dụng tối đa **1 mã giảm giá** và có thể kết hợp ưu đãi miễn phí vận chuyển (đơn từ 300.000đ). "
                    + "Nếu bạn nhập mã báo lỗi, hãy gửi tên mã để mình kiểm tra điều kiện áp dụng giúp bạn nhé!";
        }

        // 8. Return / Exchange / Warranty / Missing Items
        if (containsAny(normalized, "doi tra", "tra hang", "bao hanh", "hu hong", "sai mau", "thieu hang", "bi vo", "loi san pham")) {
            if (containsAny(normalized, "thieu", "sai mau", "sai mon", "bi vo")) {
                return psychPrefix + "Shop hỗ trợ **gửi bù hoặc đổi mới miễn phí trong 24h** đối với đơn thiếu món, sai mẫu hoặc hư hỏng vận chuyển. "
                        + "Bạn vui lòng cung cấp **mã đơn hàng** và giữ lại ảnh kiện hàng để nhân viên CSKH xử lý ngay nhé.";
            }
            if (normalized.contains("bao hanh")) {
                return psychPrefix + "Sản phẩm được **bảo hành chính hãng 12 tháng** theo mã đơn hàng hoặc số điện thoại mua hàng. "
                        + "Bạn gửi giúp mình **mã đơn hàng** và tình trạng lỗi để mình hướng dẫn tiếp nhận bảo hành nhanh nhất nhé.";
            }
            return psychPrefix + "Shop hỗ trợ **đổi trả miễn phí trong 7 ngày** nếu sản phẩm lỗi kỹ thuật hoặc không đúng mô tả. "
                    + "Bạn vui lòng gửi **mã đơn hàng** để mình kiểm tra điều kiện đổi trả giúp bạn nhé!";
        }

        // 9. Technical / Account issues
        if (containsAny(normalized,
                "dang nhap", "mat khau", "quen mat khau", "otp", "khong vao duoc",
                "bi loi", "loi he thong", "crash", "lag", "tai khoan", "khoa tai khoan", "bi hack")) {
            if (normalized.contains("otp")) {
                return psychPrefix + "Nếu chưa nhận được mã OTP, bạn hãy kiểm tra hộp thư rác/tin nhắn chặn hoặc chờ 60 giây rồi bấm gửi lại. "
                        + "Nếu vẫn chưa nhận được, bạn gửi giúp mình **SĐT/Email đăng ký** để kỹ thuật viên kiểm tra ngay nhé.";
            }
            return psychPrefix + "Để bảo vệ tài khoản và khắc phục nhanh lỗi này, bạn vui lòng cho mình biết **SĐT/Email đăng ký** và **thông báo lỗi hiển thị trên màn hình** nhé!";
        }

        // 10. Product consultation
        if (containsAny(normalized, "tu van", "san pham", "gia bao nhieu", "con hang", "thong so", "size", "mau sac", "nen chon", "phan van")) {
            return psychPrefix + "Bạn đang quan tâm đến **tên/mã sản phẩm** nào và nhu cầu sử dụng của mình ra sao ạ? "
                    + "Bạn chia sẻ thêm để mình gợi ý lựa chọn phù hợp nhất nhé.";
        }

        // 11. Multi-turn fallback when last AI asked for order code
        if (wasLastAiAskingForOrderCode(recentMessages)) {
            return psychPrefix + "Mình chưa thấy mã đơn hàng hợp lệ trong tin nhắn vừa rồi. "
                    + "Bạn vui lòng nhập mã đơn theo dạng **#DH01** hoặc **DH02** để mình kiểm tra ngay cho bạn nhé!";
        }

        // 12. Psychology-anchored fallback
        if (psychology != CustomerPsychology.NEUTRAL) {
            return psychPrefix + "Mình đã ghi nhận nội dung thuộc chủ đề \"" + room.getTopic()
                    + "\". Bạn vui lòng gửi thêm **mã đơn hàng** hoặc chi tiết vấn đề để mình hỗ trợ ngay nhé!";
        }

        if (topicNorm.contains("don hang")) {
            return "Mình đã tiếp nhận câu hỏi thuộc chủ đề \"" + room.getTopic()
                    + "\". Bạn gửi giúp mình **mã đơn hàng** (ví dụ #DH01) hoặc nêu rõ vấn đề (giao chậm, hủy đơn, đổi địa chỉ) để mình kiểm tra ngay nhé!";
        }
        if (topicNorm.contains("thanh toan")) {
            return "Mình đã tiếp nhận yêu cầu về \"" + room.getTopic()
                    + "\". Bạn vui lòng gửi **mã đơn hàng hoặc mã giao dịch** để mình kiểm tra và hỗ trợ chính xác nhất nhé!";
        }

        return "Mình đã ghi nhận nội dung thuộc chủ đề \"" + room.getTopic()
                + "\". Bạn vui lòng chia sẻ thêm chi tiết (mã đơn, mã giao dịch hoặc lỗi cụ thể) để mình kiểm tra và hỗ trợ bạn chu đáo nhất nhé!";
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

    public enum CustomerPsychology {
        ANXIOUS,
        FRUSTRATED,
        URGENT,
        HESITANT,
        POSITIVE,
        NEUTRAL
    }

    public record OrderRecord(String code, String status, String eta, String amount, boolean cancellable) {
    }
}
