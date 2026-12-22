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
    void Mock_클라이언트는_INT_TR_01_계약과_시드_기준_모의은행_A_B_목록을_반환한다() {
        List<TradeAccountCandidate> candidates = mockClient.listAccountCandidates(10L);

        assertThat(candidates).hasSize(2);
        assertThat(candidates)
            .extracting(TradeAccountCandidate::bankCode)
            .containsExactly("901", "902");
        assertThat(candidates)
            .extracting(TradeAccountCandidate::bankName)
            .containsExactly("모의은행 A", "모의은행 B");
        assertThat(candidates)
            .allSatisfy(c -> {
                assertThat(c.maskedNumber()).contains("***");
                assertThat(c.holderName()).isNotBlank();
                assertThat(c.fintechUseNum()).hasSize(24);
            });
    }

    @Test
    void 미설정_가드_클라이언트는_503_UPSTREAM_UNAVAILABLE을_반환한다() {
        assertThatThrownBy(() -> unconfiguredClient.listAccountCandidates(10L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
