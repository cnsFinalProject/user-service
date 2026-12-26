package com.br.user.client;

import com.br.user.dto.ActiveContractsResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * contract-service OpenFeign 클라이언트 (INT-CTR-01).
 * 공통 FeignCommonConfig가 X-Service-Token 헤더, GatewayHeaderRelay, InternalApiErrorDecoder를 자동 적용한다.
 */
@FeignClient(
    name = "contract-service",
    url = "${CONTRACT_SERVICE_URL:http://localhost:8082}"
)
public interface ContractServiceFeignClient {

    @GetMapping("/internal/users/{userId}/active-contracts")
    ActiveContractsResponse findActiveContracts(@PathVariable("userId") long userId);
}
