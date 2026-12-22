package com.br.user.client;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발 및 테스트용 Mock 계좌 후보 클라이언트.
 * {@code user.trade.mock=true}일 때만 활성화되며, 명세 API-USR-06(SIGNUP 등록 주계좌 1개)과
 * INT-TR-01 시드 기준에 맞춰 모의은행 A 계좌 1건을 반환한다.
 */
@Component
@ConditionalOnProperty(name = "user.trade.mock", havingValue = "true")
public class MockTradeAccountClient implements TradeAccountClient {

    private static final TradeAccountCandidate MOCK_BANK_A = new TradeAccountCandidate(
        "acct_ref_mock_901_001",
        "901",
        "모의은행 A",
        "모의은행 A 입출금",
        "901-***-***123",
        "홍길동",
        "199000000000000000000001"
    );

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn) {
        return List.of(MOCK_BANK_A);
    }
}
