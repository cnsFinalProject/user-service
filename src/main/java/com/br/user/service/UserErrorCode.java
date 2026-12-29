package com.br.user.service;

import com.br.common.error.ErrorCode;
import org.springframework.http.HttpStatus;

/**
 * user-service 전용 오류 코드 (API 명세서 오류 코드 탭 기준).
 * 공통 오류 코드(VALIDATION_FAILED, UNAUTHENTICATED 등)는 common의 CommonErrorCode를 그대로 사용한다.
 */
public enum UserErrorCode implements ErrorCode {

    LOGIN_ID_TAKEN(HttpStatus.CONFLICT, "이미 사용 중인 아이디예요."),
    PASSWORD_POLICY(HttpStatus.UNPROCESSABLE_CONTENT, "비밀번호는 8자 이상이며 영문 소문자, 숫자, 특수문자를 모두 포함해야 해요."),
    PASSWORD_CONFIRM_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "비밀번호와 비밀번호 확인이 일치하지 않아요."),
    TERMS_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "필수 약관에 모두 동의해 주세요."),
    TERMS_VERSION_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "약관이 변경되었어요. 최신 약관을 다시 확인해 주세요."),
    SIGNUP_EXPIRED(HttpStatus.GONE, "가입 기한이 지났어요. 회원가입을 처음부터 다시 진행해 주세요."),
    IDENTITY_NOT_VERIFIED(HttpStatus.UNPROCESSABLE_CONTENT, "본인인증이 완료되지 않았어요. 다시 시도해 주세요."),
    IDENTITY_MISMATCH(HttpStatus.FORBIDDEN, "본인인증 정보가 회원 정보와 일치하지 않아요."),
    UNDERAGE(HttpStatus.UNPROCESSABLE_CONTENT, "만 19세 이상만 가입할 수 있어요."),
    DUPLICATE_IDENTITY(HttpStatus.CONFLICT, "이미 가입된 본인인증 정보예요."),
    PIN_POLICY(HttpStatus.UNPROCESSABLE_CONTENT, "쓸 수 없는 PIN이에요. 같은 숫자·이어지는 숫자·생년월일을 피해 6자리 숫자로 정해 주세요."),
    PIN_CONFIRM_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "PIN과 PIN 확인이 일치하지 않아요."),
    ACCOUNT_NOT_CANDIDATE(HttpStatus.UNPROCESSABLE_CONTENT, "선택할 수 없는 계좌예요. 계좌 목록을 다시 확인해 주세요."),
    ACCOUNT_OWNER_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "본인 명의 계좌만 주계좌로 등록할 수 있어요."),
    CONSENT_REQUIRED(HttpStatus.UNPROCESSABLE_CONTENT, "오픈뱅킹 필수 약관에 모두 동의해 주세요."),
    LOGIN_FAILED(HttpStatus.UNAUTHORIZED, "아이디나 비밀번호가 맞지 않아요."),
    KAKAO_AUTH_FAILED(HttpStatus.UNPROCESSABLE_CONTENT, "카카오 인증에 실패했어요. 다시 시도해 주세요."),
    KAKAO_NOT_LINKED(HttpStatus.NOT_FOUND, "연결된 카카오 계정이 없어요. 먼저 로그인해 카카오를 연결해 주세요."),
    KAKAO_ALREADY_LINKED(HttpStatus.CONFLICT, "이미 연결된 카카오 계정이에요."),
    ACCOUNT_WITHDRAWN(HttpStatus.FORBIDDEN, "탈퇴한 계정이에요."),
    ACCOUNT_SUSPENDED(HttpStatus.FORBIDDEN, "이용이 제한된 계정이에요. 고객센터에 문의해 주세요."),
    VERIFICATION_TOKEN_INVALID(HttpStatus.UNPROCESSABLE_CONTENT, "본인인증 확인이 만료되었거나 유효하지 않아요. 다시 인증해 주세요."),
    ACCOUNT_NOT_FOUND(HttpStatus.NOT_FOUND, "본인인증 정보로 가입된 계정을 찾지 못했어요."),
    PASSWORD_SAME_AS_BEFORE(HttpStatus.UNPROCESSABLE_CONTENT, "지금 사용 중인 비밀번호와 같은 비밀번호는 쓸 수 없어요."),
    PIN_NOT_SET(HttpStatus.FORBIDDEN, "PIN이 아직 설정되지 않았어요."),
    PIN_LOCKED(HttpStatus.LOCKED, "PIN을 5번 틀려 잠겼어요. 본인인증 후 PIN을 다시 설정해 주세요."),
    PIN_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "PIN이 일치하지 않아요."),
    PIN_APPROVAL_INVALID(HttpStatus.FORBIDDEN, "PIN 승인 토큰이 유효하지 않거나 만료되었어요."),
    CURRENT_PASSWORD_MISMATCH(HttpStatus.UNPROCESSABLE_CONTENT, "지금 비밀번호가 맞지 않아요."),
    PIN_SAME_AS_BEFORE(HttpStatus.UNPROCESSABLE_CONTENT, "지금 사용 중인 PIN과 같은 번호는 쓸 수 없어요."),
    WITHDRAWAL_BLOCKED(HttpStatus.CONFLICT, "끝나지 않은 약속이 있어 탈퇴할 수 없어요."),
    MEMBER_NOT_FOUND(HttpStatus.NOT_FOUND, "회원을 찾을 수 없어요.");

    private final HttpStatus status;
    private final String message;

    UserErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    @Override
    public HttpStatus status() {
        return status;
    }

    @Override
    public String message() {
        return message;
    }
}
