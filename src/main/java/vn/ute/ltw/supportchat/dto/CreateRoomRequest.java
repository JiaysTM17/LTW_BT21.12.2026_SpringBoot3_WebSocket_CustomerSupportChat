package vn.ute.ltw.supportchat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateRoomRequest(
        @NotBlank(message = "Vui lòng nhập họ tên khách hàng")
        @Size(max = 100, message = "Tên không vượt quá 100 ký tự")
        String customerName,

        @Size(max = 120, message = "Thông tin liên hệ không vượt quá 120 ký tự")
        String customerContact,

        @NotBlank(message = "Vui lòng chọn hoặc nhập chủ đề hỗ trợ")
        @Size(max = 120, message = "Chủ đề không vượt quá 120 ký tự")
        String topic,

        @Size(max = 1000, message = "Tin nhắn mở đầu không vượt quá 1000 ký tự")
        String initialMessage
) {
}
