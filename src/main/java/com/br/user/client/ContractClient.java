package com.br.user.client;

import com.br.user.dto.ActiveContractsResponse;

/**
 * contract-service 내부 조회(INT-CTR-01) 추상화 클라이언트.
 * 회원 탈퇴(API-USR-22) 시 끝나지 않은 계약(scope=ACTIVE) 존재 여부를 조회한다.
 */
public interface ContractClient {

    /**
     * INT-CTR-01: 탈퇴를 막는 진행 중 계약 목록을 조회한다.
     * 통신 오류·타임아웃·비정상 응답 시 503 UPSTREAM_UNAVAILABLE을 던져야 하며 절대 0건으로 간주하지 않는다.
     */
    ActiveContractsResponse findActiveContracts(long userId);
}
