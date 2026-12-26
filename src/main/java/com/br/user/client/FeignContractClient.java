package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.ActiveContractsResponse;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * contract-service INT-CTR-01 실연동 OpenFeign 어댑터.
 * {@code user.contract.mock=false}(기본값)일 때 활성화된다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "user.contract.mock", havingValue = "false", matchIfMissing = true)
public class FeignContractClient implements ContractClient {

    private final ContractServiceFeignClient feignClient;

    @Override
    public ActiveContractsResponse findActiveContracts(long userId) {
        final ActiveContractsResponse response;
        try {
            response = feignClient.findActiveContracts(userId);
        } catch (BusinessException e) {
            // InternalApiErrorDecoder가 5xx를 UPSTREAM_UNAVAILABLE로 변환한 경우 포함
            log.warn("contract-service INT-CTR-01 호출 실패(BusinessException): userId={}, code={}",
                userId, e.getErrorCode(), e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        } catch (FeignException e) {
            log.warn("contract-service INT-CTR-01 호출 실패(FeignException): userId={}, status={}",
                userId, e.status(), e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        } catch (RuntimeException e) {
            log.warn("contract-service INT-CTR-01 호출 중 통신 오류 발생: userId={}, 예외={}",
                userId, e.getClass().getSimpleName(), e);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        if (response == null
            || response.count() == null
            || response.contracts() == null
            || response.count() < 0
            || response.count() != response.contracts().size()) {
            log.error("contract-service INT-CTR-01 비정상 응답 수신: userId={}, count={}, size={}",
                userId,
                response != null ? response.count() : null,
                response != null && response.contracts() != null ? response.contracts().size() : null);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return response;
    }
}
