package com.br.user.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * API 응답용 개인정보 마스킹 유틸리티 (API 명세서 표시 규칙 기준).
 */
public final class PersonalInfoMasker {

    private static final DateTimeFormatter YEAR_MONTH_FORMATTER = DateTimeFormatter.ofPattern("yyyy.MM");

    private PersonalInfoMasker() {
    }

    /** 생년월일 마스킹: 1999-04-15 → 1999.04.** */
    public static String maskBirthDate(LocalDate birthDate) {
        if (birthDate == null) {
            return "";
        }
        return birthDate.format(YEAR_MONTH_FORMATTER) + ".**";
    }

    /** 휴대폰 번호 마스킹: 01012345678 → 010-****-5678, 0101234567 → 010-***-4567 */
    public static String maskPhone(String rawPhone) {
        if (rawPhone == null) {
            return "";
        }
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.length() == 11) {
            return digits.substring(0, 3) + "-****-" + digits.substring(7);
        }
        if (digits.length() == 10) {
            return digits.substring(0, 3) + "-***-" + digits.substring(6);
        }
        if (digits.length() >= 4) {
            return "***-" + digits.substring(digits.length() - 4);
        }
        return "***";
    }

    /** 로그인 아이디 일부 마스킹: baro2026 → ba****** */
    public static String maskLoginId(String loginId) {
        if (loginId == null || loginId.isBlank()) {
            return "";
        }
        String stripped = loginId.strip();
        if (stripped.length() <= 2) {
            return stripped.charAt(0) + "*".repeat(Math.max(stripped.length() - 1, 1));
        }
        return stripped.substring(0, 2) + "*".repeat(stripped.length() - 2);
    }

    /**
     * 실명 마스킹 (코드 포인트 단위):
     * - 1자: {@code *}
     * - 2자: {@code 김*}
     * - 3자 이상 순수 한글: 첫 글자 + 중간 {@code *} + 마지막 글자 ({@code 홍*동}, {@code 남**수})
     * - 영문·혼합 이름: 첫 글자 + 나머지 {@code *} ({@code J********})
     */
    public static String maskName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return null;
        }
        int[] codePoints = rawName.codePoints()
            .filter(cp -> !Character.isWhitespace(cp) && !Character.isSpaceChar(cp))
            .toArray();
        int len = codePoints.length;
        if (len == 0) {
            return null;
        }
        if (len == 1) {
            return "*";
        }
        String first = new String(codePoints, 0, 1);
        if (len == 2) {
            return first + "*";
        }
        boolean allHangul = true;
        for (int cp : codePoints) {
            if (cp < 0xAC00 || cp > 0xD7A3) {
                allHangul = false;
                break;
            }
        }
        if (allHangul) {
            String last = new String(codePoints, len - 1, 1);
            return first + "*".repeat(len - 2) + last;
        }
        return first + "*".repeat(len - 1);
    }

    /** 휴대폰 번호에서 숫자만 추출해 뒤 4자리를 반환한다 (앞자리 0 보존, 4자리 미만 시 null). */
    public static String extractPhoneLast4(String rawPhone) {
        if (rawPhone == null || rawPhone.isBlank()) {
            return null;
        }
        String digits = rawPhone.replaceAll("[^0-9]", "");
        if (digits.length() < 4) {
            return null;
        }
        return digits.substring(digits.length() - 4);
    }

    /**
     * 계좌번호 마스킹: 앞 3자리와 뒤 3자리만 노출하고 중간은 가린다 (예: 9011234567123 → 901-***-***123).
     * 6자리 이하 짧은 값은 뒤 3자리만 남기거나 전체 마스킹한다.
     */
    public static String maskAccountNumber(String rawAccountNumber) {
        if (rawAccountNumber == null || rawAccountNumber.isBlank()) {
            return "***";
        }
        String digits = rawAccountNumber.replaceAll("[^0-9]", "");
        if (digits.length() <= 3) {
            return "***";
        }
        if (digits.length() <= 6) {
            return "***-" + digits.substring(digits.length() - 3);
        }
        return digits.substring(0, 3) + "-***-***" + digits.substring(digits.length() - 3);
    }
}
