package com.br.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * INT-USR-03 PIN 승인 토큰 1회 원자 소비 요청 DTO.
 */
public record ConsumePinApprovalRequest(
    @NotBlank(message = "승인 토큰은 필수입니다.")
    String approvalToken,

    @NotNull(message = "회원 ID는 필수입니다.")
    @Positive(message = "회원 ID는 양수여야 합니다.")
    Long userId,

    @NotNull(message = "승인 용도는 필수입니다.")
    PinApprovalPurpose purpose,

    Long targetId,

    @NotBlank(message = "작업 식별자(operationId)는 필수입니다.")
    String operationId
) {
    @Override
    public String toString() {
        return "ConsumePinApprovalRequest[approvalToken=***, userId=" + userId
            + ", purpose=" + purpose
            + ", targetId=" + targetId
            + ", operationId=" + operationId + "]";
    }
}
