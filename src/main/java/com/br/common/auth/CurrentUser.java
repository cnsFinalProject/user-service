package com.br.common.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 컨트롤러 파라미터에 붙이면 gateway 헤더로 AuthUser를 채워 준다.
 * X-User-Id가 없으면 401 UNAUTHENTICATED로 끝난다.
 *
 * <pre>
 * &#64;GetMapping("/api/v1/contracts/{contractId}")
 * ContractDetail get(&#64;CurrentUser AuthUser user, &#64;PathVariable long contractId) { ... }
 * </pre>
 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface CurrentUser {
}
