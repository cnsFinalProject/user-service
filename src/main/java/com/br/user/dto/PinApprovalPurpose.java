package com.br.user.dto;

/**
 * PIN 1회용 승인 토큰(API-USR-09 · INT-USR-03) 용도.
 */
public enum PinApprovalPurpose {
    /** 대여 송금 (targetId = contractId 필수) */
    DISBURSE,
    /** 상환 송금 / 갚기 (targetId = installmentId 필수) */
    REPAY,
    /** PIN 변경 (targetId 생략) */
    CHANGE_PIN
}
