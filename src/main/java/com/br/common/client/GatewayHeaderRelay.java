package com.br.common.client;

import com.br.common.web.GatewayHeaders;
import com.br.common.web.TraceIdFilter;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * 다른 서비스를 부를 때 traceId와 gateway가 붙인 사용자 헤더를 그대로 넘긴다.
 * 그래서 받는 쪽도 @CurrentUser로 같은 사용자를 알고, 로그에 같은 traceId가 찍힌다.
 * 요청 밖(Kafka 소비, @Scheduled)에서 부르면 traceId만 넘긴다.
 * 코드에서 직접 넣은 헤더는 덮어쓰지 않는다.
 */
class GatewayHeaderRelay implements RequestInterceptor {

    private static final List<String> USER_HEADERS = List.of(
            GatewayHeaders.USER_ID,
            GatewayHeaders.USER_ROLE,
            GatewayHeaders.SESSION_ID,
            GatewayHeaders.SIGNUP_ID,
            GatewayHeaders.DEVICE_ID);

    @Override
    public void apply(RequestTemplate template) {
        putIfAbsent(template, GatewayHeaders.TRACE_ID, TraceIdFilter.current());

        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            for (String name : USER_HEADERS) {
                putIfAbsent(template, name, request.getHeader(name));
            }
        }
    }

    private static void putIfAbsent(RequestTemplate template, String name, String value) {
        if (value != null && !value.isBlank() && !template.headers().containsKey(name)) {
            template.header(name, value);
        }
    }
}
