package com.br.user;

import com.br.common.auth.AuthUser;
import com.br.common.auth.CurrentUser;
import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 공통 뼈대 확인용. 테스트 클래스패스에만 있다. */
@RestController
@RequestMapping("/test")
class TestController {

    private final DownstreamClient downstream;

    TestController(DownstreamClient downstream) {
        this.downstream = downstream;
    }

    record Body(@NotBlank String name, @Min(1) int amount) {
    }

    @PostMapping("/body")
    Body body(@Valid @RequestBody Body body) {
        return body;
    }

    @GetMapping("/param")
    String param(@RequestParam @Min(1) int size) {
        return "ok";
    }

    @GetMapping("/me")
    AuthUser me(@CurrentUser AuthUser user) {
        return user;
    }

    @GetMapping("/business")
    void business() {
        throw new BusinessException(CommonErrorCode.INVALID_STATE, Map.of("status", "SIGNED"));
    }

    @GetMapping("/call/{path}")
    Map<String, Object> call(@PathVariable String path) {
        return downstream.call(path);
    }

    @GetMapping("/boom")
    void boom() {
        throw new IllegalStateException("boom");
    }
}
