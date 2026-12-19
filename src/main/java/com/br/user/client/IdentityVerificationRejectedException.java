package com.br.user.client;

/**
 * 포트원 본인인증 조회 결과 자체가 유효하지 않거나 인증이 완료되지 않았을 때 발생하는 클라이언트 예외.
 *
 * <p>외부 통신 장애(5xx·타임아웃)는 {@code CommonErrorCode.UPSTREAM_UNAVAILABLE}로 처리하고,
 * 인증 미완료({@code READY}/{@code FAILED})·존재하지 않는 인증 ID(404)·응답 필수값 누락 등
 * 도메인 거절 사유는 이 예외로 구분해 호출 서비스가 API 명세의 오류 코드로 변환할 수 있게 한다.
 *
 * <p>TODO(결정필요): API 명세서 오류 코드 탭의 본인인증 실패 오류 코드 확정 및 {@code UserErrorCode} 병합 후
 * {@code IdentityVerificationService}에서 해당 {@code BusinessException}으로 변환한다.
 */
public class IdentityVerificationRejectedException extends RuntimeException {

    private final Reason reason;

    public IdentityVerificationRejectedException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason getReason() {
        return reason;
    }

    public enum Reason {
        NOT_FOUND,
        NOT_VERIFIED,
        RESPONSE_MISMATCH,
        INCOMPLETE_CUSTOMER
    }
}
