package com.br.user.service;

import java.util.Map;

/**
 * 금결원 3자리 은행 코드(bank_cd) → 표시용 은행명 매퍼.
 * API-USR-19(내 정보 조회)에서 user DB의 bank_cd만으로 AccountView.bankName을 구성할 때 사용한다.
 */
public final class BankCodeCatalog {

    private static final Map<String, String> BANK_NAMES = Map.ofEntries(
        Map.entry("002", "산업은행"),
        Map.entry("003", "기업은행"),
        Map.entry("004", "국민은행"),
        Map.entry("007", "수협은행"),
        Map.entry("011", "농협은행"),
        Map.entry("020", "우리은행"),
        Map.entry("023", "SC제일은행"),
        Map.entry("027", "씨티은행"),
        Map.entry("031", "iM뱅크"),
        Map.entry("032", "부산은행"),
        Map.entry("034", "광주은행"),
        Map.entry("035", "제주은행"),
        Map.entry("037", "전북은행"),
        Map.entry("039", "경남은행"),
        Map.entry("045", "새마을금고"),
        Map.entry("048", "신협"),
        Map.entry("071", "우체국"),
        Map.entry("081", "하나은행"),
        Map.entry("088", "신한은행"),
        Map.entry("089", "케이뱅크"),
        Map.entry("090", "카카오뱅크"),
        Map.entry("092", "토스뱅크"),
        Map.entry("901", "모의은행 A"),
        Map.entry("902", "모의은행 B")
    );

    private BankCodeCatalog() {
    }

    public static String resolveName(String bankCode) {
        if (bankCode == null || bankCode.isBlank()) {
            return "알 수 없는 은행";
        }
        String stripped = bankCode.strip();
        return BANK_NAMES.getOrDefault(stripped, "은행(" + stripped + ")");
    }
}
