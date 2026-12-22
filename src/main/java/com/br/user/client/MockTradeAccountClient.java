package com.br.user.client;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 로컬 개발 및 테스트용 Mock 계좌 후보 클라이언트.
 * {@code user.trade.mock=true}일 때만 활성화되며, 명세 API-USR-06(SIGNUP 등록 주계좌 1개)과
 * INT-TR-01 시드 기준에 맞춰 모의은행 A 계좌 1건을 반환한다.
 * 예금주 이름은 {@code user.trade.mock-holder-name} 설정값으로 받아 실명 대조 검증을 유지하며,
 * 핀테크이용번호는 tb_mbr_bacnt_m의 전역 UNIQUE 제약을 충족하도록 회원별로 고유한 24자리 값을 생성한다.
 */
@Component
@ConditionalOnProperty(name = "user.trade.mock", havingValue = "true")
public class MockTradeAccountClient implements TradeAccountClient {

    static final String MOCK_ACCOUNT_REF = "acct_ref_mock_901_001";
    static final String MOCK_ACCOUNT_NUMBER = "9011234567123";
    private static final String MOCK_MASKED_NUMBER = "901-***-***123";
    private static final Instant MOCK_VERIFIED_AT = Instant.parse("2026-12-22T00:00:00Z");

    private final String mockHolderName;

    public MockTradeAccountClient(
        @Value("${user.trade.mock-holder-name:홍길동}") String mockHolderName
    ) {
        this.mockHolderName = mockHolderName;
    }

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn) {
        return List.of(new TradeAccountCandidate(
            MOCK_ACCOUNT_REF,
            "901",
            "모의은행 A",
            "모의은행 A 입출금",
            MOCK_MASKED_NUMBER,
            mockHolderName,
            mockFintechUseNum(memberSn)
        ));
    }

    @Override
    public Optional<ResolvedPrimaryAccount> resolveAccountForPrimary(Long memberSn, String candidateId) {
        if (!MOCK_ACCOUNT_REF.equals(candidateId)) {
            return Optional.empty();
        }
        return Optional.of(new ResolvedPrimaryAccount(
            MOCK_ACCOUNT_REF,
            "901",
            "모의은행 A",
            "모의은행 A 입출금",
            MOCK_MASKED_NUMBER,
            mockHolderName,
            mockFintechUseNum(memberSn),
            MOCK_ACCOUNT_NUMBER,
            MOCK_VERIFIED_AT
        ));
    }

    private static String mockFintechUseNum(Long memberSn) {
        long safeSn = memberSn != null && memberSn > 0 ? memberSn : 0L;
        return String.format("1990%020d", safeSn);
    }
}
