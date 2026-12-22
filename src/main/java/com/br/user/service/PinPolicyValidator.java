package com.br.user.service;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * 송금·상환 PIN(6자리 숫자) 정책 검증기 (F-USR-08-2, FrontEnd pinRules.ts와 동일 규칙).
 * - 숫자 6자리 필수
 * - 같은 숫자 3번 연속 금지 (예: 111)
 * - 1씩 오르거나 내리는 숫자 3개 연속 금지 (예: 123, 321 — 9 다음 0은 연속 아님)
 * - 회원 생년월일의 월일 4자리(MMdd) 포함 또는 6자리(yyMMdd) 일치 금지
 */
public final class PinPolicyValidator {

    private static final Pattern SIX_DIGITS = Pattern.compile("^\\d{6}$");
    private static final Pattern THREE_REPEATED = Pattern.compile("(\\d)\\1\\1");
    private static final DateTimeFormatter MMDD = DateTimeFormatter.ofPattern("MMdd");
    private static final DateTimeFormatter YYMMDD = DateTimeFormatter.ofPattern("yyMMdd");

    private PinPolicyValidator() {
    }

    public static boolean isValid(String pin, LocalDate birthDate) {
        if (pin == null || !SIX_DIGITS.matcher(pin).matches()) {
            return false;
        }
        if (THREE_REPEATED.matcher(pin).find()) {
            return false;
        }
        if (hasSequentialThreeDigits(pin)) {
            return false;
        }
        return !matchesBirthDate(pin, birthDate);
    }

    private static boolean hasSequentialThreeDigits(String pin) {
        for (int i = 0; i + 2 < pin.length(); i++) {
            int a = pin.charAt(i) - '0';
            int b = pin.charAt(i + 1) - '0';
            int c = pin.charAt(i + 2) - '0';
            if ((b - a == 1 && c - b == 1) || (a - b == 1 && b - c == 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesBirthDate(String pin, LocalDate birthDate) {
        if (birthDate == null) {
            return false;
        }
        String mmdd = birthDate.format(MMDD);
        String yymmdd = birthDate.format(YYMMDD);
        return pin.contains(mmdd) || pin.equals(yymmdd);
    }
}
