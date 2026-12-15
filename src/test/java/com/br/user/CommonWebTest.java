package com.br.user;

import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.web.TraceIdFilter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@IntegrationTest
class CommonWebTest {

    @Autowired
    WebApplicationContext context;

    @Autowired
    TraceIdFilter traceIdFilter;

    MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(traceIdFilter).build();
    }

    @Test
    void gateway가_준_traceId를_응답_헤더와_오류_본문에_그대로_쓴다() throws Exception {
        mvc.perform(get("/test/business").header("X-Trace-Id", "abc123"))
                .andExpect(header().string("X-Trace-Id", "abc123"))
                .andExpect(jsonPath("$.traceId").value("abc123"));
    }

    @Test
    void traceId가_없으면_새로_만든다() throws Exception {
        mvc.perform(get("/test/business"))
                .andExpect(header().string("X-Trace-Id", matchesPattern("[0-9a-f]{32}")))
                .andExpect(jsonPath("$.traceId").value(matchesPattern("[0-9a-f]{32}")));
    }

    @Test
    void 업무_오류는_코드_상태_details를_그대로_싣는다() throws Exception {
        mvc.perform(get("/test/business"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.details.status").value("SIGNED"))
                .andExpect(jsonPath("$.fieldErrors").isEmpty());
    }

    @Test
    void 본문_검증_실패는_400과_fieldErrors() throws Exception {
        mvc.perform(post("/test/body").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"amount\":0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2));
    }

    @Test
    void 깨진_JSON은_400() throws Exception {
        mvc.perform(post("/test/body").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void 쿼리_값_제약_실패는_400과_fieldErrors() throws Exception {
        mvc.perform(get("/test/param").param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("size"));
    }

    @Test
    void gateway_헤더로_로그인_사용자를_채운다() throws Exception {
        mvc.perform(get("/test/me")
                        .header("X-User-Id", "42")
                        .header("X-User-Role", "USER")
                        .header("X-Session-Id", "s-1")
                        .header("X-Device-Id", "d-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(42))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.sessionId").value("s-1"))
                .andExpect(jsonPath("$.deviceId").value("d-1"));
    }

    @Test
    void 사용자_헤더가_없으면_401() throws Exception {
        mvc.perform(get("/test/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void 없는_주소는_404_NOT_FOUND() throws Exception {
        mvc.perform(get("/no-such-path"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void 예상하지_못한_예외는_500이고_내부_문장을_숨긴다() throws Exception {
        mvc.perform(get("/test/boom"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not("boom")));
    }

    @Test
    void 상태_확인_주소가_열려_있다() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk());
    }

    @Test
    void Swagger_문서가_나오고_로그인_사용자는_입력_칸에서_빠진다() throws Exception {
        mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("user-service"))
                .andExpect(jsonPath("$.paths['/test/me'].get.parameters").doesNotExist());
    }
}
