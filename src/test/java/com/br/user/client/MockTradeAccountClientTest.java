package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.AccountCandidatePurpose;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TradeAccountClient Mock 및 미설정 가드 단위 테스트")
class MockTradeAccountClientTest {

    private final MockTradeAccountClient mockClient = new MockTradeAccountClient();
    private final UnconfiguredTradeAccountClient unconfiguredClient = new UnconfiguredTradeAccountClient();

    @Test
    void SIGNUP_목적은_본인_명의_모의_계좌_후보_2건을_마스킹된_번호로_반환한다() {
        List<TradeAccountCandidate> candidates = mockClient.listAccountCandidates(10L, AccountCandidatePurpose.SIGNUP);

        assertThat(candidates).hasSize(2);
        assertThat(candidates)
            .extracting(TradeAccountCandidate::accountRef)
            .containsExactly("acct_ref_mock_kb_001", "acct_ref_mock_shinhan_002");
        assertThat(candidates)
            .allSatisfy(c -> assertThat(c.maskedNumber()).contains("***"));
    }

    @Test
    void CHANGE_목적은_현재_주계좌를_제외한_모의_후보_1건을_반환한다() {
        List<TradeAccountCandidate> candidates = mockClient.listAccountCandidates(10L, AccountCandidatePurpose.CHANGE);

        assertThat(candidates).hasSize(1);
        assertThat(candidates.get(0).accountRef()).isEqualTo("acct_ref_mock_shinhan_002");
    }

    @Test
    void 미설정_가드_클라이언트는_503_UPSTREAM_UNAVAILABLE을_반환한다() {
        assertThatThrownBy(() -> unconfiguredClient.listAccountCandidates(10L, AccountCandidatePurpose.SIGNUP))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
