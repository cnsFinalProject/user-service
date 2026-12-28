package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import feign.FeignException;
import feign.Request;
import feign.RequestTemplate;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("INT-TR-01 HttpTradeAccountClient 단위 테스트")
class HttpTradeAccountClientTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-28T02:00:00Z");
    private static final String VALID_FINTECH = "199000000000000000000001";

    private final TradeServiceFeignClient feignClient = mock(TradeServiceFeignClient.class);
    private final HttpTradeAccountClient client = new HttpTradeAccountClient(
        feignClient,
        Clock.fixed(FIXED_NOW, ZoneOffset.UTC)
    );

    @Test
    void 정상_응답이면_계좌_후보_목록을_그대로_반환한다() {
        TradeAccountCandidate candidate = validCandidate("acc_1234567890abcdef1234");
        when(feignClient.getBankAccounts(10L)).thenReturn(new TradeBankAccountListResponse(List.of(candidate)));

        List<TradeAccountCandidate> result = client.listAccountCandidates(10L);

        assertThat(result).containsExactly(candidate);
    }

    @Test
    void 빈_계좌_목록이면_오류_없이_빈_목록을_반환한다() {
        when(feignClient.getBankAccounts(10L)).thenReturn(new TradeBankAccountListResponse(List.of()));

        assertThat(client.listAccountCandidates(10L)).isEmpty();
    }

    @Test
    void candidateId가_일치하면_원문_없이_대표계좌_상세를_반환한다() {
        TradeAccountCandidate candidate = validCandidate("acc_1234567890abcdef1234");
        when(feignClient.getBankAccounts(10L)).thenReturn(new TradeBankAccountListResponse(List.of(candidate)));

        Optional<ResolvedPrimaryAccount> resolved = client.resolveAccountForPrimary(10L, "acc_1234567890abcdef1234");

        assertThat(resolved).isPresent();
        ResolvedPrimaryAccount account = resolved.get();
        assertThat(account.accountRef()).isEqualTo("acc_1234567890abcdef1234");
        assertThat(account.bankCode()).isEqualTo("901");
        assertThat(account.maskedNumber()).isEqualTo("901-***-***123");
        assertThat(account.holderName()).isEqualTo("홍길동");
        assertThat(account.fintechUseNum()).isEqualTo(VALID_FINTECH);
        assertThat(account.accountNumber()).isNull();
        assertThat(account.verifiedAt()).isEqualTo(FIXED_NOW);
    }

    @Test
    void candidateId가_목록에_없으면_빈_Optional을_반환한다() {
        when(feignClient.getBankAccounts(10L))
            .thenReturn(new TradeBankAccountListResponse(List.of(validCandidate("acc_other"))));

        assertThat(client.resolveAccountForPrimary(10L, "acc_missing")).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "   ")
    void candidateId가_비어있으면_호출_없이_빈_Optional을_반환한다(String blankId) {
        assertThat(client.resolveAccountForPrimary(10L, blankId)).isEmpty();
        verifyNoInteractions(feignClient);
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, -1L})
    void 회원번호가_양수가_아니면_예외를_던진다(long invalidMemberSn) {
        assertThatIllegalArgumentException().isThrownBy(() -> client.listAccountCandidates(invalidMemberSn));
        verifyNoInteractions(feignClient);
    }

    @Test
    void 회원번호가_null이면_예외를_던진다() {
        assertThatIllegalArgumentException().isThrownBy(() -> client.listAccountCandidates(null));
        verifyNoInteractions(feignClient);
    }

    @Test
    void 하위_서비스_BusinessException은_503_UPSTREAM_UNAVAILABLE로_변환한다() {
        when(feignClient.getBankAccounts(10L))
            .thenThrow(new BusinessException(CommonErrorCode.INVALID_STATE));

        assertUpstreamUnavailable();
    }

    @Test
    void FeignException은_503_UPSTREAM_UNAVAILABLE로_변환한다() {
        Request request = Request.create(
            Request.HttpMethod.GET,
            "http://trade-service:8080/internal/bank/accounts?userId=10",
            Map.of(),
            null,
            StandardCharsets.UTF_8,
            new RequestTemplate()
        );
        when(feignClient.getBankAccounts(10L))
            .thenThrow(new FeignException.ServiceUnavailable("down", request, null, Map.of()));

        assertUpstreamUnavailable();
    }

    @Test
    void 통신_예외는_503_UPSTREAM_UNAVAILABLE로_변환한다() {
        when(feignClient.getBankAccounts(10L)).thenThrow(new RuntimeException("timeout"));

        assertUpstreamUnavailable();
    }

    @Test
    void 응답이나_items가_null이면_503_UPSTREAM_UNAVAILABLE을_던진다() {
        when(feignClient.getBankAccounts(10L)).thenReturn(null);
        assertUpstreamUnavailable();

        when(feignClient.getBankAccounts(10L)).thenReturn(new TradeBankAccountListResponse(null));
        assertUpstreamUnavailable();
    }

    @Test
    void 은행코드나_핀테크이용번호_형식이_잘못되면_503_UPSTREAM_UNAVAILABLE을_던진다() {
        TradeAccountCandidate badBank = new TradeAccountCandidate(
            "acc_1", "90", "모의은행 A", "모의은행 A 입출금", "901-***-***123", "홍길동", VALID_FINTECH
        );
        when(feignClient.getBankAccounts(10L)).thenReturn(new TradeBankAccountListResponse(List.of(badBank)));
        assertUpstreamUnavailable();

        TradeAccountCandidate badFintech = new TradeAccountCandidate(
            "acc_1", "901", "모의은행 A", "모의은행 A 입출금", "901-***-***123", "홍길동", "short"
        );
        when(feignClient.getBankAccounts(10L)).thenReturn(new TradeBankAccountListResponse(List.of(badFintech)));
        assertUpstreamUnavailable();
    }

    private void assertUpstreamUnavailable() {
        assertThatThrownBy(() -> client.listAccountCandidates(10L))
            .isInstanceOf(BusinessException.class)
            .extracting("errorCode")
            .isEqualTo(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    private static TradeAccountCandidate validCandidate(String accountRef) {
        return new TradeAccountCandidate(
            accountRef,
            "901",
            "모의은행 A",
            "모의은행 A 입출금",
            "901-***-***123",
            "홍길동",
            VALID_FINTECH
        );
    }
}
