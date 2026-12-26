package com.br.user.client;

import com.br.user.dto.ActiveContractsResponse;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 로컬 단독 실행 전용 Mock contract-service 클라이언트.
 * {@code user.contract.mock=true}(application-local.yaml)일 때만 활성화된다.
 */
@Component
@ConditionalOnProperty(name = "user.contract.mock", havingValue = "true")
public class MockContractClient implements ContractClient {

    @Override
    public ActiveContractsResponse findActiveContracts(long userId) {
        return new ActiveContractsResponse(0, List.of());
    }
}
