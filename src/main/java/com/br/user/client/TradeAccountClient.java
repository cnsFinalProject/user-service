package com.br.user.client;

import com.br.user.dto.AccountCandidatePurpose;
import java.util.List;

/**
 * trade-service 내부 계좌 조회 클라이언트 추상화.
 * - local / test 프로필: {@link MockTradeAccountClient}가 모의 본인 명의 계좌 후보를 반환한다.
 * - dev / prod 프로필: trade-service 내부 API 연동 전까지 {@link UnconfiguredTradeAccountClient}가
 *   503 UPSTREAM_UNAVAILABLE을 반환하며, 실연동 시 HttpTradeAccountClient로 교체한다.
 */
public interface TradeAccountClient {

    /**
     * 회원의 본인 명의 주계좌 후보 목록을 조회한다.
     *
     * @param memberSn 회원 일련번호(tb_mbr_m.sn)
     * @param purpose 조회 목적(SIGNUP / CHANGE)
     * @return 본인 명의 계좌 후보 목록 (계좌번호 원문 미포함)
     */
    List<TradeAccountCandidate> listAccountCandidates(Long memberSn, AccountCandidatePurpose purpose);
}
