package com.br.user.client;

import java.util.List;
import java.util.Optional;

/**
 * trade-service 내부 계좌 조회(INT-TR-01) 클라이언트 추상화.
 * - {@code user.trade.mock=true}: {@link MockTradeAccountClient}가 모의 계좌 후보·상세를 반환한다.
 * - {@code user.trade.mock=false} (기본): trade-service 실연동(#48) 전까지
 *   {@link UnconfiguredTradeAccountClient}가 503 UPSTREAM_UNAVAILABLE을 반환한다.
 */
public interface TradeAccountClient {

    /**
     * trade-service(INT-TR-01)에 등록된 회원의 전체 계좌 목록을 조회한다.
     * SIGNUP/CHANGE 목적에 따른 필터링은 user-service에서 수행하며, 일치 계좌가 없으면 빈 목록을 반환한다.
     */
    List<TradeAccountCandidate> listAccountCandidates(Long memberSn);

    /**
     * API-USR-08 대표계좌 확정을 위해 선택한 candidateId(accountRef)의 계좌 상세를 조회한다.
     * 후보에 존재하지 않는 ID이면 {@link Optional#empty()}를 반환한다.
     */
    Optional<ResolvedPrimaryAccount> resolveAccountForPrimary(Long memberSn, String candidateId);
}
