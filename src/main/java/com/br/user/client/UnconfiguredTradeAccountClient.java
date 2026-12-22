package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * {@code user.trade.mock=false}(기본값) 환경에서 trade-service 내부 계좌 API 실연동(#48) 전까지
 * Mock 데이터가 노출되지 않도록 차단하는 안전 가드 구현체.
 * trade-service 실연동 PR(#48)에서 HttpTradeAccountClient로 교체한다.
 */
@Component
@ConditionalOnProperty(name = "user.trade.mock", havingValue = "false", matchIfMissing = true)
public class UnconfiguredTradeAccountClient implements TradeAccountClient {

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn) {
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }

    @Override
    public Optional<ResolvedPrimaryAccount> resolveAccountForPrimary(Long memberSn, String candidateId) {
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
