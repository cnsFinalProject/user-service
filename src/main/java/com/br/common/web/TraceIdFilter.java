package com.br.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * gateway가 붙인 X-Trace-Id를 MDC에 넣어 이 요청의 모든 로그와 오류 응답에 같은 값이 찍히게 한다.
 * gateway를 거치지 않은 요청(서비스끼리 부를 때 헤더를 빠뜨린 경우, 로컬 테스트)은 새로 만든다.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    public static final String MDC_KEY = "traceId";
    private static final Pattern ALLOWED = Pattern.compile("[A-Za-z0-9-]{1,64}");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceId = request.getHeader(GatewayHeaders.TRACE_ID);
        if (traceId == null || !ALLOWED.matcher(traceId).matches()) {
            traceId = UUID.randomUUID().toString().replace("-", "");
        }
        MDC.put(MDC_KEY, traceId);
        response.setHeader(GatewayHeaders.TRACE_ID, traceId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    /** 지금 요청의 traceId. Feign 호출이나 쪽지(outbox)에 실어 보낼 때 쓴다. */
    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
