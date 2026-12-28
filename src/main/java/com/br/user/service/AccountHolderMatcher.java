package com.br.user.service;

final class AccountHolderMatcher {

    private AccountHolderMatcher() {}

    static boolean isSameHolderName(String memberName, String holderName) {
        if (memberName == null || holderName == null) {
            return false;
        }
        String normalizedMember = memberName.replaceAll("\\s+", "");
        String normalizedHolder = holderName.replaceAll("\\s+", "");
        return !normalizedMember.isEmpty() && normalizedMember.equals(normalizedHolder);
    }
}
