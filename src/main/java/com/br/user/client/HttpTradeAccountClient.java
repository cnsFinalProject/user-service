package com.br.user.client;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import feign.FeignException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "user.trade.mock", havingValue = "false", matchIfMissing = true)
public class HttpTradeAccountClient implements TradeAccountClient {

    private final TradeServiceFeignClient feignClient;
    private final Clock clock;

    @Override
    public List<TradeAccountCandidate> listAccountCandidates(Long memberSn) {
        if (memberSn == null || memberSn <= 0) {
            throw new IllegalArgumentException("회원 일련번호는 양수여야 합니다.");
        }

        final TradeBankAccountListResponse response;
        try {
            response = feignClient.getBankAccounts(memberSn);
        } catch (BusinessException e) {
            log.warn("INT-TR-01 호출 실패 userId={}, code={}, exception={}",
                memberSn, e.getErrorCode(), e.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        } catch (FeignException e) {
            log.warn("INT-TR-01 호출 실패 userId={}, status={}, exception={}",
                memberSn, e.status(), e.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        } catch (RuntimeException e) {
            log.warn("INT-TR-01 통신 오류 userId={}, exception={}", memberSn, e.getClass().getSimpleName());
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }

        if (response == null || response.items() == null || !response.items().stream().allMatch(this::isValid)) {
            log.error("INT-TR-01 비정상 응답 userId={}", memberSn);
            throw new BusinessException(CommonErrorCode.UPSTREAM_UNAVAILABLE);
        }
        return response.items();
    }

    private boolean isValid(TradeAccountCandidate account) {
        return account != null
            && account.accountRef() != null && !account.accountRef().isBlank()
            && account.bankCode() != null && account.bankCode().matches("[0-9]{3}")
            && account.maskedNumber() != null && !account.maskedNumber().isBlank()
            && account.holderName() != null && !account.holderName().isBlank()
            && account.fintechUseNum() != null && account.fintechUseNum().matches("[A-Za-z0-9]{24}");
    }

    @Override
    public Optional<ResolvedPrimaryAccount> resolveAccountForPrimary(Long memberSn, String candidateId) {
        if (candidateId == null || candidateId.isBlank()) {
            return Optional.empty();
        }
        return listAccountCandidates(memberSn).stream()
            .filter(c -> candidateId.equals(c.accountRef()))
            .findFirst()
            .map(c -> new ResolvedPrimaryAccount(
                c.accountRef(), c.bankCode(), c.bankName(), c.productName(), c.maskedNumber(),
                c.holderName(), c.fintechUseNum(), null, Instant.now(clock)
            ));
    }
}
