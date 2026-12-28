package com.br.user.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "trade-service", url = "${br.trade.base-url:http://trade-service:8080}")
public interface TradeServiceFeignClient {

    @GetMapping("/internal/bank/accounts")
    TradeBankAccountListResponse getBankAccounts(@RequestParam("userId") long userId);
}
