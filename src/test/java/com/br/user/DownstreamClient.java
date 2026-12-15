package com.br.user;

import java.util.Map;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** 공통 Feign 설정 확인용. FeignTest가 띄운 가짜 서비스를 부른다. */
@FeignClient(name = "downstream", url = "${test.downstream-url}")
interface DownstreamClient {

    @GetMapping("/internal/{path}")
    Map<String, Object> call(@PathVariable String path);
}
