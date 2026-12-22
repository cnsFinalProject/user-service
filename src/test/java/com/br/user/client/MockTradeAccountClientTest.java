package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TradeAccountClient Mock 및 미설정 가드 단위 테스트")
class MockTradeAccountClientTest {

    private final MockTradeAccountClient mockClient = new MockTradeAccountClient("홍길동");
    private final UnconfiguredTradeAccountClient unconfiguredClient = new UnconfiguredTradeAccountClient();

    @Test
    void Mock_클라이언트는_명세와_시드_기준에_맞춰_모의은행_A_계좌_1건을_반환한다() {
        List<TradeAccountCandidate> candidates = mockClient.listAccountCandidates(10L);

        assertThat(candidates).hasSize(1);
        TradeAccountCandidate candidate = candidates.get(0);
        assertThat(candidate.bankCode()).isEqualTo("901");
        assertThat(candidate.bankName()).isEqualTo("모의은행 A");
        assertThat(candidate.maskedNumber()).contains("***");
        assertThat(candidate.holderName()).isEqualTo("홍길동");
        assertThat(candidate.fintechUseNum()).hasSize(24);
    }

    @Test
    void Mock_대표계좌_상세_조회시_일치하는_candidateId는_가상_계좌번호와_예금주를_반환하고_불일치는_empty를_반환한다() {
        Optional<ResolvedPrimaryAccount> resolved = mockClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001");
        assertThat(resolved).isPresent();
        assertThat(resolved.get().accountNumber()).isEqualTo("9011234567123");
        assertThat(resolved.get().holderName()).isEqualTo("홍길동");
        assertThat(resolved.get().toString()).doesNotContain("9011234567123");

        assertThat(mockClient.resolveAccountForPrimary(10L, "unknown_ref")).isEmpty();
    }

    @Test
    void 서로_다른_두_회원은_고유한_24자리_모의_핀테크이용번호를_받으며_목록과_상세가_일치한다() {
        String member10List = mockClient.listAccountCandidates(10L).get(0).fintechUseNum();
        String member10Detail = mockClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001").orElseThrow().fintechUseNum();
        String member11List = mockClient.listAccountCandidates(11L).get(0).fintechUseNum();

        assertThat(member10List).hasSize(24).isEqualTo(member10Detail);
        assertThat(member11List).hasSize(24).isNotEqualTo(member10List);
    }

    @Test
    void 미설정_가드_클라이언트는_후보_조회와_상세_조회_모두_503_UPSTREAM_UNAVAILABLE을_반환한다() {
        assertThatThrownBy(() -> unconfiguredClient.listAccountCandidates(10L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);

        assertThatThrownBy(() -> unconfiguredClient.resolveAccountForPrimary(10L, "acct_ref_mock_901_001"))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
