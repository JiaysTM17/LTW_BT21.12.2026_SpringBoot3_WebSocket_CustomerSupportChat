# Bài Tập: Tìm hiểu WebSocket & Xây dựng Hệ thống Chat Hỗ trợ Khách hàng với Spring Boot

> **Môn học:** Lập Trình Web  
> **Sinh viên thực hiện:** Trương Gia Kiệt — MSSV: `24110032`  
> **Ngày thực hiện:** 21/12/2026  

---

## Mục lục
1. [Yêu cầu đề bài](#1-yêu-cầu-đề-bài)
2. [Phần 1: Cơ chế hoạt động của WebSocket](#2-phần-1-cơ-chế-hoạt-động-của-websocket)
   - [2.1. WebSocket là gì?](#21-websocket-là-gì)
   - [2.2. So sánh WebSocket với HTTP Polling, Long Polling & SSE](#22-so-sánh-websocket-với-http-polling-long-polling--sse)
   - [2.3. Quá trình bắt tay (WebSocket Handshake)](#23-quá-trình-bắt-tay-websocket-handshake)
   - [2.4. Truyền dữ liệu (Data Framing) & Vòng đời kết nối](#24-truyền-dữ-liệu-data-framing--vòng-đời-kết-nối)
   - [2.5. STOMP over WebSocket và SockJS trong Spring Boot](#25-stomp-over-websocket-và-sockjs-trong-spring-boot)
3. [Phần 2: Ứng dụng Chat Hỗ trợ Khách hàng (Spring Boot + WebSocket)](#3-phần-2-ứng-dụng-chat-hỗ-trợ-khách-hàng-spring-boot--websocket)
   - [3.1. Công nghệ sử dụng](#31-công-nghệ-sử-dụng)
   - [3.2. Kiến trúc hệ thống & Luồng xử lý](#32-kiến-trúc-hệ-thống--luồng-xử-lý)
   - [3.3. Cấu trúc thư mục dự án](#33-cấu-trúc-thư-mục-dự-án)
   - [3.4. Danh sách WebSocket Destinations & REST API](#34-danh-sách-websocket-destinations--rest-api)
   - [3.5. Các tính năng đã xây dựng](#35-các-tính-năng-đã-xây-dựng)
4. [Hướng dẫn cài đặt, chạy và kiểm thử](#4-hướng-dẫn-cài-đặt-chạy-và-kiểm-thử)

---

## 1. Yêu cầu đề bài

- Tìm hiểu về **cơ chế hoạt động của WebSocket**.
- Vận dụng **WebSocket** và **Spring Boot** để xây dựng **chức năng chat hỗ trợ khách hàng** (Customer Support Chat).
- Tạo repository trên GitHub, đẩy toàn bộ mã nguồn lên GitHub và nộp link lên hệ thống UtexLMS.

---

## 2. Phần 1: Cơ chế hoạt động của WebSocket

### 2.1. WebSocket là gì?
**WebSocket** (chuẩn **RFC 6455**) là một giao thức truyền thông ở tầng ứng dụng cung cấp kênh giao tiếp **song công toàn phần (Full-Duplex)** trên **một kết nối TCP duy nhất** và được duy trì liên tục giữa Client (trình duyệt) và Server.

Khác với mô hình HTTP truyền thống (Client gửi Request → Server trả Response → đóng/tái sử dụng kết nối và Server **không thể tự chủ động đẩy dữ liệu** xuống Client), WebSocket cho phép cả Client và Server **chủ động gửi dữ liệu cho nhau bất kỳ lúc nào** với độ trễ rất thấp và chi phí header cực nhỏ (chỉ từ 2–14 bytes cho mỗi frame dữ liệu).

### 2.2. So sánh WebSocket với HTTP Polling, Long Polling & SSE

| Tiêu chí | HTTP Short Polling | HTTP Long Polling | Server-Sent Events (SSE) | WebSocket |
| :--- | :--- | :--- | :--- | :--- |
| **Chiều giao tiếp** | Client → Server (hỏi định kỳ) | Client → Server (giữ kết nối chờ) | Một chiều (Server → Client) | **Hai chiều (Full-Duplex)** |
| **Kết nối TCP** | Mở/đóng liên tục mỗi chu kỳ | Mở lại sau mỗi lần nhận phản hồi | Duy trì 1 kết nối HTTP | **1 kết nối TCP bền vững** |
| **Độ trễ (Latency)** | Cao (phụ thuộc chu kỳ poll) | Trung bình | Thấp | **Rất thấp (Real-time)** |
| **Overhead Header** | Rất lớn (gửi đủ HTTP header mỗi lần) | Lớn | Nhỏ sau khi kết nối | **Cực nhỏ (2–14 bytes/frame)** |
| **Phù hợp cho** | Dữ liệu ít thay đổi | Thông báo đơn giản | Bảng tin, stock ticker | **Chat, game, cộng tác trực tuyến** |

### 2.3. Quá trình bắt tay (WebSocket Handshake)
Một kết nối WebSocket luôn bắt đầu bằng một **HTTP/1.1 GET Request** yêu cầu nâng cấp giao thức (*Protocol Upgrade*):

1. **Client gửi HTTP Upgrade Request:**
   ```http
   GET /ws-support HTTP/1.1
   Host: localhost:8080
   Upgrade: websocket
   Connection: Upgrade
   Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==
   Sec-WebSocket-Version: 13
   ```
2. **Server xác thực và phản hồi `101 Switching Protocols`:**
   Server lấy giá trị `Sec-WebSocket-Key`, ghép với chuỗi GUID chuẩn `258EAFA5-E914-47DA-95CA-C5AB0DC85B11`, băm SHA-1 rồi mã hóa Base64 để tạo ra `Sec-WebSocket-Accept`:
   ```http
   HTTP/1.1 101 Switching Protocols
   Upgrade: websocket
   Connection: Upgrade
   Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=
   ```
3. Sau mã `101`, kết nối HTTP được chuyển hẳn sang giao thức nhị phân **WebSocket** trên chính socket TCP đó.

### 2.4. Truyền dữ liệu (Data Framing) & Vòng đời kết nối
- **Data Framing:** Dữ liệu được đóng gói thành các *frame* (Text UTF-8, Binary, Continuation, Close, Ping, Pong). Frame từ Client gửi lên Server luôn được **masking** (che mặt nạ 4 bytes) để tránh lỗi cache poisoning ở các proxy trung gian.
- **Heartbeat (Ping / Pong):** Server hoặc Client gửi `Ping` frame (`0x9`), bên nhận trả lời `Pong` frame (`0xA`) để kiểm tra kết nối còn sống hay đã đứt.
- **Vòng đời kết nối:**
  - `onopen`: Handshake thành công, kênh truyền sẵn sàng.
  - `onmessage`: Nhận dữ liệu mới từ đầu bên kia.
  - `onerror`: Xảy ra lỗi kết nối/truyền tải.
  - `onclose`: Một trong hai bên gửi `Close` frame (`0x8`) để đóng kết nối có kiểm soát.

### 2.5. STOMP over WebSocket và SockJS trong Spring Boot
WebSocket thuần chỉ định nghĩa truyền tải chuỗi/nhị phân thô, chưa có khái niệm *định tuyến tin nhắn*, *phòng chat (room)* hay *publish/subscribe*. Do đó, Spring Boot kết hợp:
- **STOMP (Simple Text Oriented Messaging Protocol):** Giao thức nhắn tin chuẩn chạy trên WebSocket với các frame `CONNECT`, `SUBSCRIBE`, `SEND`, `MESSAGE`, `DISCONNECT`:
  - `/app/...`: Tiền tố cho các tin nhắn Client gửi lên để `@MessageMapping` trong Controller xử lý.
  - `/topic/...`: Kênh Publish/Subscribe (1-nhiều) để phát tin nhắn tới tất cả các client đang đăng ký (ví dụ: `/topic/room.{roomId}`, `/topic/agent/rooms`).
  - `/queue/...` & `/user/...`: Kênh gửi tin nhắn riêng cho từng người dùng cụ thể.
- **SockJS:** Thư viện mô phỏng WebSocket ở phía Client và Server. Nếu mạng/proxy/firewall chặn WebSocket, SockJS tự động chuyển sang giao thức dự phòng (*XHR Streaming*, *Long Polling*) mà không cần sửa code nghiệp vụ.

---

## 3. Phần 2: Ứng dụng Chat Hỗ trợ Khách hàng (Spring Boot + WebSocket)

### 3.1. Công nghệ sử dụng
- **Ngôn ngữ & Framework:** Java 21, Spring Boot 3.4.1
- **Real-time Messaging:** Spring WebSocket (`spring-boot-starter-websocket`), STOMP, SockJS
- **Lưu trữ dữ liệu:** Spring Data JPA + H2 Database (In-Memory, chạy ngay không cần cài đặt MySQL rời)
- **Giao diện (Frontend):** Thymeleaf, HTML5, CSS3, Vanilla JavaScript, WebJars (`sockjs-client` 1.5.1, `stomp-websocket` 2.3.4)
- **Kiểm thử:** JUnit 5, Spring Boot Test (`WebSocketStompClient` + `TestRestTemplate`)

### 3.2. Kiến trúc hệ thống & Luồng xử lý

```mermaid
sequenceDiagram
    autonumber
    participant C as Khách hàng (/)
    participant API as Spring REST & WS Controller
    participant DB as H2 Database (JPA)
    participant B as STOMP Message Broker
    participant A as Nhân viên CSKH (/agent)

    A->>B: SUBSCRIBE /topic/agent/rooms & /topic/stats
    C->>API: POST /api/support/rooms (Tạo phiên hỗ trợ)
    API->>DB: Lưu SupportRoom (WAITING) + tin nhắn khởi tạo
    API->>B: Phát SupportRoomDto tới /topic/agent/rooms
    B-->>A: Cập nhật hàng đợi phiên hỗ trợ ngay lập tức
    C->>B: SUBSCRIBE /topic/room.{roomId}
    A->>B: SUBSCRIBE /topic/room.{roomId}
    A->>API: SEND /app/agent.accept/{roomId}
    API->>DB: Cập nhật trạng thái ACTIVE + agentName
    API->>B: Phát thông báo hệ thống tới /topic/room.{roomId}
    C->>API: SEND /app/chat.send/{roomId}
    API->>DB: Lưu ChatMessage
    API->>B: Broadcast ChatMessageDto tới /topic/room.{roomId}
    B-->>C: Hiển thị tin nhắn real-time
    B-->>A: Hiển thị tin nhắn real-time
```

### 3.3. Cấu trúc thư mục dự án

```text
Src/
├── mvnw, mvnw.cmd, .mvn/                  # Maven Wrapper (chạy không cần cài Maven)
├── pom.xml                                # Cấu hình dependencies Spring Boot 3.4.1
├── README.md                              # Tài liệu thuyết trình & hướng dẫn
└── src/
    ├── main/
    │   ├── java/vn/ute/ltw/supportchat/
    │   │   ├── WebsocketSupportChatApplication.java
    │   │   ├── config/
    │   │   │   ├── WebSocketConfig.java           # Cấu hình STOMP endpoint & Broker
    │   │   │   └── WebSocketEventListener.java    # Theo dõi kết nối/ngắt kết nối WS
    │   │   ├── controller/
    │   │   │   ├── PageController.java            # Điều hướng / (Customer) và /agent (Agent)
    │   │   │   ├── SupportRestController.java     # REST API phòng chat, lịch sử, đánh giá
    │   │   │   └── SupportWebSocketController.java# @MessageMapping xử lý chat real-time
    │   │   ├── dto/                               # Các Java Record DTO
    │   │   ├── model/                             # Entity JPA (SupportRoom, ChatMessage) & Enums
    │   │   ├── repository/                        # Spring Data JPA Repositories
    │   │   └── service/
    │   │       ├── AiSupportService.java          # Trợ lý AI phân tích tâm lý, tra cứu đơn/chính sách & Gemini API
    │   │       └── SupportChatService.java        # Nghiệp vụ tạo phòng, nhận phòng, gửi tin, đóng phiên
    │   └── resources/
    │       ├── application.properties             # Cấu hình H2, JPA, Port 8080
    │       ├── static/
    │       │   ├── css/support-chat.css           # Giao diện Customer & Agent Desk
    │       │   └── js/
    │       │       ├── customer-chat.js           # Client STOMP cho Khách hàng
    │       │       └── agent-chat.js              # Client STOMP cho Nhân viên CSKH
    │       └── templates/
    │           ├── customer.html                  # Trang Hỗ trợ Khách hàng (/)
    │           └── agent.html                     # Trang Agent Desk (/agent)
    └── test/
        └── java/vn/ute/ltw/supportchat/
            └── SupportChatIntegrationTest.java    # Kiểm thử tích hợp REST + STOMP WebSocket
```

### 3.4. Danh sách WebSocket Destinations & REST API

#### WebSocket / STOMP
- **Handshake Endpoint:** `/ws-support` (hỗ trợ SockJS fallback)
- **Gửi lên Server (`/app`):**
  - `/app/chat.send/{roomId}` — Gửi tin nhắn chat trong phòng `{roomId}`.
  - `/app/chat.typing/{roomId}` — Gửi sự kiện đang nhập (`typing: true/false`).
  - `/app/agent.accept/{roomId}` — Nhân viên CSKH tiếp nhận phiên hỗ trợ từ trạng thái `WAITING` → `ACTIVE`.
  - `/app/chat.close/{roomId}` — Kết thúc phiên hỗ trợ (`CLOSED`).
- **Đăng ký nhận dữ liệu (`/topic`):**
  - `/topic/room.{roomId}` — Nhận toàn bộ tin nhắn chat và thông báo hệ thống của phòng `{roomId}`.
  - `/topic/room.{roomId}.typing` — Nhận trạng thái đang nhập của đối phương.
  - `/topic/agent/rooms` — Nhân viên nhận cập nhật danh sách phòng theo thời gian thực.
  - `/topic/stats` — Nhận số lượng kết nối WebSocket đang hoạt động.

#### REST API (`/api/support`)
- `POST /api/support/rooms` — Tạo phiên hỗ trợ mới.
- `GET /api/support/rooms?status=...` — Lấy danh sách phiên hỗ trợ (lọc theo `WAITING`, `ACTIVE`, `CLOSED`).
- `GET /api/support/rooms/{roomId}` — Lấy thông tin chi tiết phòng và toàn bộ lịch sử tin nhắn.
- `POST /api/support/rooms/{roomId}/read` — Đánh dấu đã đọc tin nhắn cho nhân viên.
- `POST /api/support/rooms/{roomId}/ai-suggest` — Tạo gợi ý câu trả lời ngắn gọn, đúng trọng tâm bằng AI cho nhân viên CSKH.
- `POST /api/support/rooms/{roomId}/rating` — Khách hàng gửi đánh giá (1–5 sao) sau khi kết thúc phiên.
- `GET /api/support/stats` — Lấy thống kê số kết nối WebSocket hiện tại.

### 3.5. Các tính năng đã xây dựng
- **Trợ lý AI CSKH (Thấu hiểu tâm lý & Đúng trọng tâm):**
  - Tự động phản hồi qua WebSocket khi phiên đang ở trạng thái `WAITING` (chưa có nhân viên tiếp nhận), hiển thị quy trình 2 bước: *"Trợ lý AI đang phân tích câu hỏi..."* → *"Trợ lý AI đang kiểm tra dữ liệu hỗ trợ..."*.
  - **Nhận diện tâm lý khách hàng (`CustomerPsychology`):** Điều chỉnh giọng điệu theo 5 trạng thái (`ANXIOUS` — trấn an khi lo mất tiền/bảo mật; `FRUSTRATED` — xin lỗi chân thành khi bức xúc; `URGENT` — trả lời ngắn gọn, ưu tiên khẩn; `HESITANT` — tư vấn nhẹ nhàng kèm cam kết đổi trả 7 ngày; `POSITIVE` — cảm ơn & mời đánh giá) và tự động gắn cờ `[ƯU TIÊN - AI]` trên bảng điều khiển nhân viên.
  - **Tra cứu & Ghi nhớ ngữ cảnh đa lượt:** Tích hợp kho đơn hàng mẫu (`#DH01`, `#DH02`, `#DH03`, `#DH2026`) và chính sách CSKH (phí ship, đổi trả 7 ngày, bảo hành 12 tháng, hoàn tiền 1–3 ngày, hóa đơn VAT, voucher, OTP); ghi nhớ mã đơn qua nhiều lượt hỏi.
  - Tự động **nhường quyền** khi nhân viên bấm **Tiếp nhận hỗ trợ** (`ACTIVE`), đồng thời cung cấp nút **Gợi ý AI** ngay trong trang Agent Desk.
  - Kiểm soát chặt chẽ phạm vi trả lời: bám sát chủ đề phiên hỗ trợ, không bịa đặt thông tin nội bộ và lịch sự từ chối các câu hỏi lạc đề. Hỗ trợ kết nối **Gemini API** (`gemini-2.5-flash` qua biến môi trường `GEMINI_API_KEY`) hoặc tự động dùng bộ xử lý ngữ cảnh tiếng Việt tích hợp sẵn khi chạy offline.
- **Phía Khách hàng (`/`):**
  - Điền thông tin (Tên, SĐT/Email), chọn nhanh chủ đề hỗ trợ và nhập câu hỏi ban đầu.
  - Trò chuyện thời gian thực với nhân viên CSKH, hiển thị trạng thái kết nối WebSocket và trạng thái phiên (`ĐANG CHỜ`, `ĐANG HỖ TRỢ`, `ĐÃ KẾT THÚC`).
  - Chỉ báo *Nhân viên đang nhập...* (Typing Indicator), câu hỏi nhanh, tự khôi phục phiên chat khi tải lại trang (`sessionStorage`).
  - Kết thúc phiên và đánh giá chất lượng phục vụ (1–5 sao + nhận xét).
- **Phía Nhân viên CSKH (`/agent`):**
  - Bảng thống kê real-time: Tổng phiên, Đang chờ, Đang hỗ trợ, Đã đóng, và số kết nối WebSocket đang hoạt động.
  - Hàng đợi phiên hỗ trợ cập nhật tức thì qua WebSocket, lọc theo trạng thái, đếm số tin chưa đọc.
  - Nút **Tiếp nhận hỗ trợ**, mẫu câu trả lời nhanh (Canned Replies), chỉ báo *Khách hàng đang nhập...*, và nút **Kết thúc phiên**.

---

## 4. Hướng dẫn cài đặt, chạy và kiểm thử

### Yêu cầu môi trường
- **Java JDK 21** trở lên.
- Không cần cài đặt Maven hay MySQL (dự án đã tích hợp sẵn Maven Wrapper và H2 Database).

### 1. Chạy kiểm thử tích hợp (REST + WebSocket STOMP)
Trên Windows (PowerShell / CMD):
```powershell
.\mvnw.cmd test
```
Trên macOS / Linux:
```bash
./mvnw test
```

### 2. Khởi chạy ứng dụng
```powershell
.\mvnw.cmd spring-boot:run
```
Ứng dụng sẽ chạy tại cổng mặc định `8080`:
- **Trang Khách hàng:** [http://localhost:8080/](http://localhost:8080/)
- **Trang Nhân viên CSKH (Agent Desk):** [http://localhost:8080/agent](http://localhost:8080/agent)
- **H2 Database Console:** [http://localhost:8080/h2-console](http://localhost:8080/h2-console) (JDBC URL: `jdbc:h2:mem:supportchatdb`, Username: `sa`, Password để trống)

### 3. Kịch bản Demo nhanh
1. Mở trình duyệt tab 1 truy cập `http://localhost:8080/agent` (đóng vai Nhân viên CSKH).
2. Mở trình duyệt tab 2 truy cập `http://localhost:8080/` (đóng vai Khách hàng), nhập tên và gửi yêu cầu hỗ trợ (ví dụ thử hỏi trạng thái đơn `#DH01`).
3. Quan sát **Trợ lý AI CSKH** hiển thị trạng thái phân tích → kiểm tra dữ liệu và tự động tra cứu trả lời đơn `#DH01` trong khi phiên đang ở trạng thái `CHỜ`.
4. Quan sát bên tab **Agent Desk**: phiên mới xuất hiện ngay lập tức ở trạng thái `CHỜ`, bấm vào phiên và chọn **Tiếp nhận hỗ trợ** (có thể bấm **Gợi ý AI** để tạo nhanh câu trả lời).
5. Nhắn tin qua lại giữa 2 tab để kiểm chứng truyền tin nhắn real-time, typing indicator, kết thúc phiên và đánh giá 5 sao.
