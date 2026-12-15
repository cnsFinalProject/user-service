package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.web.TraceIdFilter;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** OpenFeign 공통 설정: 헤더 넘기기, 오류 바꾸기, 시간 제한, 다시 보내지 않기 */
@IntegrationTest
class FeignTest {

    static final Map<String, Headers> received = new ConcurrentHashMap<>();
    static final AtomicInteger slowHits = new AtomicInteger();
    static HttpServer server;

    @DynamicPropertySource
    static void downstream(DynamicPropertyRegistry registry) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setExecutor(Executors.newFixedThreadPool(4));
        server.createContext("/internal/ok", ex -> reply(ex, 200, "{\"value\":\"ok\"}"));
        server.createContext("/internal/conflict", ex -> reply(ex, 409,
                "{\"code\":\"INVALID_STATE\",\"message\":\"지금 상태에서는 할 수 없어요.\","
                        + "\"fieldErrors\":[],\"details\":{\"status\":\"SIGNED\"},\"traceId\":\"x\"}"));
        server.createContext("/internal/own-code", ex -> reply(ex, 404,
                "{\"code\":\"PARTY_NOT_FOUND\",\"message\":\"상대를 찾을 수 없어요.\","
                        + "\"fieldErrors\":[],\"details\":{},\"traceId\":\"x\"}"));
        server.createContext("/internal/not-json", ex -> reply(ex, 404, "<html>no</html>"));
        server.createContext("/internal/boom", ex -> reply(ex, 500, "{}"));
        server.createContext("/internal/slow", ex -> {
            slowHits.incrementAndGet();
            sleep(1500);
            reply(ex, 200, "{\"value\":\"late\"}");
        });
        server.start();
        registry.add("test.downstream-url", () -> "http://localhost:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @Autowired
    WebApplicationContext context;

    @Autowired
    TraceIdFilter traceIdFilter;

    @Autowired
    DownstreamClient client;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(traceIdFilter).build();
        received.clear();
    }

    @Test
    void traceId와_사용자_헤더를_그대로_넘긴다() throws Exception {
        mvc.perform(get("/test/call/ok")
                        .header("X-Trace-Id", "t-relay")
                        .header("X-User-Id", "7")
                        .header("X-User-Role", "USER")
                        .header("X-Session-Id", "s-1")
                        .header("X-Device-Id", "d-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.value").value("ok"));

        Headers headers = received.get("/internal/ok");
        assertThat(headers.getFirst("X-Trace-Id")).isEqualTo("t-relay");
        assertThat(headers.getFirst("X-User-Id")).isEqualTo("7");
        assertThat(headers.getFirst("X-User-Role")).isEqualTo("USER");
        assertThat(headers.getFirst("X-Session-Id")).isEqualTo("s-1");
        assertThat(headers.getFirst("X-Device-Id")).isEqualTo("d-1");
        assertThat(headers.containsKey("X-Signup-Id")).isFalse();
    }

    @Test
    void 요청_밖에서_부르면_traceId만_넘긴다() {
        MDC.put(TraceIdFilter.MDC_KEY, "t-consumer");
        try {
            assertThat(client.call("ok")).containsEntry("value", "ok");
        } finally {
            MDC.remove(TraceIdFilter.MDC_KEY);
        }

        Headers headers = received.get("/internal/ok");
        assertThat(headers.getFirst("X-Trace-Id")).isEqualTo("t-consumer");
        assertThat(headers.containsKey("X-User-Id")).isFalse();
    }

    @Test
    void 상대의_업무_오류는_코드_상태_details를_그대로_넘기고_traceId는_우리_것() throws Exception {
        mvc.perform(get("/test/call/conflict").header("X-Trace-Id", "t-mine"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.message").value("지금 상태에서는 할 수 없어요."))
                .andExpect(jsonPath("$.details.status").value("SIGNED"))
                .andExpect(jsonPath("$.traceId").value("t-mine"));
    }

    @Test
    void 상대_서비스_전용_코드도_그대로_넘긴다() throws Exception {
        mvc.perform(get("/test/call/own-code"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PARTY_NOT_FOUND"));
    }

    @Test
    void 명세_모양이_아닌_4xx는_500() throws Exception {
        mvc.perform(get("/test/call/not-json"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @Test
    void 상대의_5xx는_503_UPSTREAM_UNAVAILABLE() throws Exception {
        mvc.perform(get("/test/call/boom"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
    }

    @Test
    void 시간_초과는_503이고_다시_보내지_않는다() throws Exception {
        slowHits.set(0);
        mvc.perform(get("/test/call/slow"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
        sleep(1200);
        assertThat(slowHits.get()).isEqualTo(1);
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        received.put(ex.getRequestURI().getPath(), ex.getRequestHeaders());
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
