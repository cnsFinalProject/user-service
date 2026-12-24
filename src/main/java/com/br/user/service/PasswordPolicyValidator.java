package com.br.user.service;

import com.br.common.error.BusinessException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * 회원가입(API-USR-02) · 비밀번호 재설정(API-USR-18) · 비밀번호 변경(API-USR-21) 공용 비밀번호 정책 검증기.
 *
 * <p>비밀번호 원문에는 trim/strip을 적용하지 않는다.
 */
public final class PasswordPolicyValidator {

    /** BCrypt 최대 입력 길이 (UTF-8 기준 72바이트 초과 시 BCryptPasswordEncoder가 예외를 던진다). */
    public static final int MAX_PASSWORD_BYTES = 72;

    /** 비밀번호 정책: 8자 이상, 영문 소문자·숫자·특수문자 각 1개 이상 포함, 공백 금지. */
    private static final Pattern PASSWORD_POLICY_PATTERN =
        Pattern.compile("^(?=.*[a-z])(?=.*\\d)(?=.*[^a-zA-Z0-9\\s])\\S{8,}$");

    private PasswordPolicyValidator() {
    }

    /**
     * 비밀번호 형식·길이 정책과 확인값 일치 여부를 검증한다.
     *
     * @throws BusinessException 정책 위반 시 {@link UserErrorCode#PASSWORD_POLICY},
     *                           확인값 불일치 시 {@link UserErrorCode#PASSWORD_CONFIRM_MISMATCH}
     */
    public static void validate(String password, String passwordConfirm) {
        if (!isValidFormat(password)) {
            throw new BusinessException(UserErrorCode.PASSWORD_POLICY);
        }
        if (!password.equals(passwordConfirm)) {
            throw new BusinessException(UserErrorCode.PASSWORD_CONFIRM_MISMATCH);
        }
    }

    /** 비밀번호 형식 정책과 BCrypt 72바이트 상한(UTF-8 기준), 유니코드 공백 차단을 함께 검사한다. */
    public static boolean isValidFormat(String password) {
        return password != null
            && !containsUnicodeWhitespace(password)
            && PASSWORD_POLICY_PATTERN.matcher(password).matches()
            && password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES;
    }

    private static boolean containsUnicodeWhitespace(String value) {
        return value.codePoints().anyMatch(cp -> Character.isWhitespace(cp) || Character.isSpaceChar(cp));
    }
}
