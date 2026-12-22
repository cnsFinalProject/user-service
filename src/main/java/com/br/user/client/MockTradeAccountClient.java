package com.br.user.client;

import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발 및 테스트용 Mock 계좌 후보 클라이언트.
 * {@code user.trade.mock=true}일 때만 활성화되며, INT-TR-01 실제 계약과 동일하게
 * 목적(SIGNUP/CHANGE)과 무관하게 시드 기준 모의은행 계좌 전체 목록을 반환한다.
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

    private static final TradeAccountCandidate MOCK_BANK_B = new TradeAccountCandidate(
        "acct_ref_mock_902_002",
        "902",
        "모의은행 B",
        "모의은행 B 자유입출금",
        "902-***-***456",
        "홍길동",
        "199000000000000000000002"
    );

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn) {
        return List.of(MOCK_BANK_A, MOCK_BANK_B);
    }
}
