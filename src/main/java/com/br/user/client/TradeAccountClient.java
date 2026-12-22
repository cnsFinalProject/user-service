package com.br.user.client;

import java.util.List;

/**
 * trade-service 내부 계좌 조회(INT-TR-01) 클라이언트 추상화.
 * - {@code user.trade.mock=true}: {@link MockTradeAccountClient}가 모의 계좌 후보를 반환한다.
 * - {@code user.trade.mock=false} (기본): trade-service 실연동(#48) 전까지
 *   {@link UnconfiguredTradeAccountClient}가 503 UPSTREAM_UNAVAILABLE을 반환한다.
 */
public interface TradeAccountClient {

    /**
     * trade-service(INT-TR-01)에 등록된 회원의 전체 계좌 목록을 조회한다.
     * SIGNUP/CHANGE 목적에 따른 필터링은 user-service에서 수행하며, 일치 계좌가 없으면 빈 목록을 반환한다.
     *
     * @param memberSn 회원 일련번호(tb_mbr_m.sn)
     * @return 등록 계좌 목록 (계좌번호 원문 미포함)
     */
    List<TradeAccountCandidate> listAccountCandidates(Long memberSn);
}
