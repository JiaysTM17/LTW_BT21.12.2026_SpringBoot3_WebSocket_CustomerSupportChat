package vn.ute.ltw.supportchat.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RatingRequest(
        @NotNull(message = "Vui lòng chọn số sao đánh giá")
        @Min(value = 1, message = "Đánh giá tối thiểu 1 sao")
        @Max(value = 5, message = "Đánh giá tối đa 5 sao")
        Integer rating,

        @Size(max = 500, message = "Nhận xét không vượt quá 500 ký tự")
        String feedback
) {
}
