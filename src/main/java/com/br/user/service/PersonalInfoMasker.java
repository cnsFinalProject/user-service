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
}
