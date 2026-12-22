package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("TradeAccountClient Mock 및 미설정 가드 단위 테스트")
class MockTradeAccountClientTest {

    private final MockTradeAccountClient mockClient = new MockTradeAccountClient();
    private final UnconfiguredTradeAccountClient unconfiguredClient = new UnconfiguredTradeAccountClient();

    @Test
    void Mock_클라이언트는_명세와_시드_기준에_맞춰_모의은행_A_계좌_1건을_반환한다() {
        List<TradeAccountCandidate> candidates = mockClient.listAccountCandidates(10L);

        assertThat(candidates).hasSize(1);
        TradeAccountCandidate candidate = candidates.get(0);
        assertThat(candidate.bankCode()).isEqualTo("901");
        assertThat(candidate.bankName()).isEqualTo("모의은행 A");
        assertThat(candidate.maskedNumber()).contains("***");
        assertThat(candidate.holderName()).isNotBlank();
        assertThat(candidate.fintechUseNum()).hasSize(24);
    }

    @Test
    void 미설정_가드_클라이언트는_503_UPSTREAM_UNAVAILABLE을_반환한다() {
        assertThatThrownBy(() -> unconfiguredClient.listAccountCandidates(10L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
