package com.br.user.dto;

import com.br.user.dto.TermsAgreementRequest.AgreementItem;
import jakarta.validation.constraints.NotBlank;
import java.util.List;

/**
 * API-USR-08 PUT /api/v1/me/pin 가입 완료 요청 DTO.
 * PIN 규칙(422 PIN_POLICY)과 오픈뱅킹 약관 누락(422 CONSENT_REQUIRED)은 서비스에서 명세 오류 코드로 검증한다.
 */
public record CompleteSignupRequest(
    @NotBlank(message = "PIN을 입력해 주세요.")
    String pin,
    @NotBlank(message = "PIN 확인을 입력해 주세요.")
    String pinConfirm,
    @NotBlank(message = "주계좌 후보를 선택해 주세요.")
    String candidateId,
    List<AgreementItem> consents
) {
    @Override
    public String toString() {
        return "CompleteSignupRequest[pin=***, pinConfirm=***, candidateId=" + candidateId
            + ", consentsSize=" + (consents != null ? consents.size() : 0) + "]";
    }
}
