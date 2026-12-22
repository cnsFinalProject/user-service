package com.br.user.client;

import com.br.user.dto.AccountCandidatePurpose;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발 및 테스트용 Mock 계좌 후보 클라이언트.
 * trade-service 실연동 전까지 API-USR-06(주계좌 후보 조회) 로컬·단위·통합 테스트에 사용한다.
 */
@Component
@Profile({"local", "test"})
public class MockTradeAccountClient implements TradeAccountClient {

    private static final TradeAccountCandidate PRIMARY_MOCK_ACCOUNT = new TradeAccountCandidate(
        "acct_ref_mock_kb_001",
        "004",
        "KB국민은행",
        "모의은행 입출금",
        "110-***-***890"
    );

    private static final TradeAccountCandidate SECONDARY_MOCK_ACCOUNT = new TradeAccountCandidate(
        "acct_ref_mock_shinhan_002",
        "088",
        "신한은행",
        "모의은행 자유입출금",
        "110-***-***456"
    );

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn, AccountCandidatePurpose purpose) {
        if (purpose == AccountCandidatePurpose.CHANGE) {
            return List.of(SECONDARY_MOCK_ACCOUNT);
        }
        return List.of(PRIMARY_MOCK_ACCOUNT, SECONDARY_MOCK_ACCOUNT);
    }
}
