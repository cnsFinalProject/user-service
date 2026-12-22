package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.AccountCandidatePurpose;
import java.util.List;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * dev/prod 환경에서 trade-service 내부 계좌 API 실연동 전까지 Mock 데이터가 노출되지 않도록
 * 차단하는 안전 가드 구현체.
 * trade-service 실연동 PR에서 HttpTradeAccountClient로 교체한다.
 */
@Component
@Profile("!local & !test")
public class UnconfiguredTradeAccountClient implements TradeAccountClient {

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn, AccountCandidatePurpose purpose) {
        throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
    }
}
