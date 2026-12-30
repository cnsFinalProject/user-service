package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.OutboxEvent;
import com.br.common.event.OutboxEventRepository;
import com.br.user.client.ContractClient;
import com.br.user.client.KakaoOAuthClient;
import com.br.user.dto.ActiveContractsResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.event.UserEvents;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.service.PiiCryptoService;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@DisplayName("WBS 3.2.10 단일 기기 로그인 연계 검증 (일반·카카오 교차 로그인, Valkey·Outbox·Refresh·Logout·보안 API)")
class SingleDeviceLoginIntegrationTest {

    @Container
    static final GenericContainer<?> VALKEY = new GenericContainer<>(
        DockerImageName.parse("valkey/valkey:8.1-alpine")
    ).withExposedPorts(6379);

    @DynamicPropertySource
    static void registerValkeyProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", VALKEY::getHost);
        registry.add("spring.data.redis.port", () -> VALKEY.getMappedPort(6379));
        registry.add("spring.data.redis.ssl.enabled", () -> "false");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private MemberCredentialRepository memberCredentialRepository;

    @Autowired
    private MemberSessionRepository memberSessionRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private PiiCryptoService piiCryptoService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private KakaoOAuthClient kakaoOAuthClient;

    @MockitoBean
    private ContractClient contractClient;

    @MockitoBean
    private KafkaTemplate<String, String> kafkaTemplate;

    @BeforeEach
    void setUp() {
        reset(kakaoOAuthClient, contractClient, kafkaTemplate);
        when(kafkaTemplate.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    void 일반_로그인_A기기에서_카카오_로그인_B기기로_교체되면_세션_이벤트_재발급_로그아웃_연계가_일관되게_동작한다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev1", "01082001001", "ci-single-dev-1", "Pass1234!", "kakao-single-1", MemberStatus.ACTIVE
        );
        when(kakaoOAuthClient.fetchKakaoUserId("kakao-code-b", "app://callback")).thenReturn("kakao-single-1");

        // 1. A기기 일반 로그인 (API-USR-11)
        JsonNode loginA = performLocalLogin("singledev1", "Pass1234!", "device-a", "trace-single-1a");
        assertThat(loginA.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(loginA.get("replacedOtherDevice").asBoolean()).isFalse();

        JWTClaimsSet claimsA = SignedJWT.parse(loginA.get("tokens").get("accessToken").asString()).getJWTClaimsSet();
        String sidA = claimsA.getStringClaim("sid");
        assertThat(claimsA.getIssuer()).isEqualTo("baroborrow-user");
        assertThat(claimsA.getSubject()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(claimsA.getStringClaim("typ")).isEqualTo("USER");
        assertValkeySession(member.getSn(), sidA, "USER", "device-a");
        assertThat(outboxEventsFor(member.getSn())).isEmpty();

        // 2. B기기 카카오 로그인 (API-USR-14) -> A기기 세션 교체 + EVT-12 발행
        JsonNode loginB = performKakaoLogin("kakao-code-b", "device-b", "trace-single-1b");
        assertThat(loginB.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(loginB.get("replacedOtherDevice").asBoolean()).isTrue();

        JWTClaimsSet claimsB = SignedJWT.parse(loginB.get("tokens").get("accessToken").asString()).getJWTClaimsSet();
        String sidB = claimsB.getStringClaim("sid");
        assertThat(sidB).isNotEqualTo(sidA);
        assertValkeySession(member.getSn(), sidB, "USER", "device-b");

        List<OutboxEvent> events = outboxEventsFor(member.getSn());
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().getEventType()).isEqualTo(UserEvents.SESSION_REPLACED);
        assertThat(events.getFirst().getTraceId()).isEqualTo("trace-single-1b");
        JsonNode evtPayload = jsonMapper.readTree(events.getFirst().getPayload());
        assertThat(evtPayload.get("userId").asLong()).isEqualTo(member.getSn());
        assertThat(evtPayload.get("oldDeviceId").asString()).isEqualTo("device-a");
        assertThat(evtPayload.get("oldSessionId").asString()).isEqualTo(sidA);
        assertThat(evtPayload.get("newDeviceId").asString()).isEqualTo("device-b");

        // 3. A기기 이전 Refresh Token으로 재발급 시도 -> 401 SESSION_REPLACED
        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", loginA.get("tokens").get("refreshToken").asString()
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));

        // 4. A기기 늦은 로그아웃 시도 -> 204 응답이지만 B기기 세션 유지 및 EVT-11 미발행
        mockMvc.perform(post("/api/v1/auth/logout")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", sidA)
                .header("X-Device-Id", "device-a"))
            .andExpect(status().isNoContent());

        assertValkeySession(member.getSn(), sidB, "USER", "device-b");
        assertThat(outboxEventsFor(member.getSn())).hasSize(1);

        // 5. B기기 Refresh Token 회전 성공 (sidB 유지 + 새 Refresh 발급 + 구 Refresh 재사용 차단 + 신 Refresh 재회전 성공)
        String initialRefreshB = loginB.get("tokens").get("refreshToken").asString();
        MvcResult refreshRes = mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", initialRefreshB
                ))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode refreshed = jsonMapper.readTree(refreshRes.getResponse().getContentAsString());
        String rotatedRefreshB = refreshed.get("tokens").get("refreshToken").asString();
        assertThat(rotatedRefreshB).isNotEqualTo(initialRefreshB);
        String refreshedSid = SignedJWT.parse(refreshed.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet()
            .getStringClaim("sid");
        assertThat(refreshedSid).isEqualTo(sidB);
        assertValkeySession(member.getSn(), sidB, "USER", "device-b");

        // 구 Refresh Token 재사용 -> 401 UNAUTHENTICATED
        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", initialRefreshB
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        // 신 Refresh Token으로 추가 재발급 성공
        MvcResult secondRefreshRes = mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", rotatedRefreshB
                ))))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode secondRefreshed = jsonMapper.readTree(secondRefreshRes.getResponse().getContentAsString());
        assertThat(secondRefreshed.get("tokens").get("refreshToken").asString()).isNotEqualTo(rotatedRefreshB);
        assertThat(SignedJWT.parse(secondRefreshed.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet().getStringClaim("sid")).isEqualTo(sidB);
    }

    @Test
    void 카카오_로그인_B기기에서_일반_로그인_A기기로_교체되어도_B기기_리프레시가_SESSION_REPLACED로_차단된다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev2", "01082001002", "ci-single-dev-2", "Pass1234!", "kakao-single-2", MemberStatus.ACTIVE
        );
        when(kakaoOAuthClient.fetchKakaoUserId("kakao-code-2", "app://callback")).thenReturn("kakao-single-2");

        JsonNode loginB = performKakaoLogin("kakao-code-2", "device-b", "trace-single-2b");
        JsonNode loginA = performLocalLogin("singledev2", "Pass1234!", "device-a", "trace-single-2a");

        assertThat(loginA.get("replacedOtherDevice").asBoolean()).isTrue();
        assertThat(outboxEventsFor(member.getSn()))
            .extracting(OutboxEvent::getEventType)
            .containsExactly(UserEvents.SESSION_REPLACED);

        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", loginB.get("tokens").get("refreshToken").asString()
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));

        String sidA = SignedJWT.parse(loginA.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet()
            .getStringClaim("sid");
        assertValkeySession(member.getSn(), sidA, "USER", "device-a");
    }

    @Test
    void PENDING_회원의_ONBOARDING_세션_교체_및_USER_승격_후_이전_토큰_오류_코드를_검증한다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev3", "01082001003", "ci-single-dev-3", "Pass1234!", null, MemberStatus.PENDING
        );

        // 1. A기기 ONBOARDING 로그인
        JsonNode onbA = performLocalLogin("singledev3", "Pass1234!", "device-onb-a", "trace-single-3a");
        assertThat(onbA.get("status").asString()).isEqualTo("PENDING");
        assertThat(onbA.get("nextStep").asString()).isEqualTo("ACCOUNT");
        String sidOnbA = SignedJWT.parse(onbA.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet()
            .getStringClaim("sid");
        assertValkeySession(member.getSn(), sidOnbA, "ONBOARDING", "device-onb-a");

        // 2. B기기 ONBOARDING 로그인 -> 교체 + EVT-12
        JsonNode onbB = performLocalLogin("singledev3", "Pass1234!", "device-onb-b", "trace-single-3b");
        assertThat(onbB.get("replacedOtherDevice").asBoolean()).isTrue();
        String sidOnbB = SignedJWT.parse(onbB.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet()
            .getStringClaim("sid");
        assertValkeySession(member.getSn(), sidOnbB, "ONBOARDING", "device-onb-b");
        assertThat(outboxEventsFor(member.getSn()))
            .extracting(OutboxEvent::getEventType)
            .containsExactly(UserEvents.SESSION_REPLACED);

        // 3. A기기 ONBOARDING Refresh -> 401 SESSION_REPLACED
        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", onbA.get("tokens").get("refreshToken").asString()
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));

        // 4. B기기 세션을 USER로 승격 -> Valkey 승격 상태 확인 후 이전 ONBOARDING Refresh는 401 UNAUTHENTICATED
        Instant now = Instant.now();
        assertThat(memberSessionRepository.promoteOnboardingToUser(
            member.getSn(), sidOnbB, "sid-promoted-user", "hash-promoted", "device-onb-b",
            now.plus(Duration.ofDays(14)), now
        )).isTrue();
        assertValkeySession(member.getSn(), "sid-promoted-user", "USER", "device-onb-b");
        ReflectionTestUtils.setField(member, "sttsCd", MemberStatus.ACTIVE);
        memberRepository.save(member);

        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", onbB.get("tokens").get("refreshToken").asString()
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void 동일_기기_재로그인시_EVT_12는_발행하지_않고_이전_리프레시_토큰만_차단한다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev4", "01082001004", "ci-single-dev-4", "Pass1234!", null, MemberStatus.ACTIVE
        );

        JsonNode first = performLocalLogin("singledev4", "Pass1234!", "device-same", "trace-single-4a");
        JsonNode second = performLocalLogin("singledev4", "Pass1234!", "device-same", "trace-single-4b");

        assertThat(second.get("replacedOtherDevice").asBoolean()).isFalse();
        assertThat(outboxEventsFor(member.getSn())).isEmpty();

        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", first.get("tokens").get("refreshToken").asString()
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));

        String sidSecond = SignedJWT.parse(second.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet()
            .getStringClaim("sid");
        assertValkeySession(member.getSn(), sidSecond, "USER", "device-same");
    }

    @Test
    void 교체된_구_세션은_비밀번호_변경을_거절하고_활성_세션_탈퇴시_Valkey_세션을_즉시_삭제한다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev5", "01082001005", "ci-single-dev-5", "Pass1234!", null, MemberStatus.ACTIVE
        );
        when(contractClient.findActiveContracts(member.getSn())).thenReturn(new ActiveContractsResponse(0, List.of()));

        JsonNode loginA = performLocalLogin("singledev5", "Pass1234!", "device-a", "trace-single-5a");
        JsonNode loginB = performLocalLogin("singledev5", "Pass1234!", "device-b", "trace-single-5b");
        String sidA = SignedJWT.parse(loginA.get("tokens").get("accessToken").asString()).getJWTClaimsSet().getStringClaim("sid");
        String sidB = SignedJWT.parse(loginB.get("tokens").get("accessToken").asString()).getJWTClaimsSet().getStringClaim("sid");

        // 1. 비밀번호 변경 확인 토큰 발급 후 구 세션(sidA)으로 변경 요청 -> 401 UNAUTHENTICATED, B세션 유지
        String changeToken = issuePasswordVerificationToken(member.getSn(), "Pass1234!", "CHANGE_PASSWORD");
        mockMvc.perform(put("/api/v1/me/password")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", sidA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "verificationToken", changeToken,
                    "newPassword", "NewPass5678!",
                    "newPasswordConfirm", "NewPass5678!"
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertValkeySession(member.getSn(), sidB, "USER", "device-b");

        // 2. 구 세션(sidA)으로 회원 탈퇴 요청 -> 401 UNAUTHENTICATED, B세션 유지, EVT-13 미발행
        String withdrawToken = issuePasswordVerificationToken(member.getSn(), "Pass1234!", "WITHDRAW");
        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", sidA)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "verificationToken", withdrawToken,
                    "retentionConsent", true
                ))))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertValkeySession(member.getSn(), sidB, "USER", "device-b");
        assertThat(outboxEventsFor(member.getSn()))
            .extracting(OutboxEvent::getEventType)
            .containsExactly(UserEvents.SESSION_REPLACED);

        // 3. 활성 세션(sidB)으로 회원 탈퇴 -> 204, Valkey 세션 즉시 삭제, EVT-13 발행
        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", sidB)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "verificationToken", withdrawToken,
                    "retentionConsent", true
                ))))
            .andExpect(status().isNoContent());

        assertThat(stringRedisTemplate.hasKey("session:" + member.getSn())).isFalse();
        assertThat(outboxEventsFor(member.getSn()))
            .extracting(OutboxEvent::getEventType)
            .containsExactly(UserEvents.SESSION_REPLACED, UserEvents.USER_WITHDRAWN);

        // 4. 탈퇴 후 B기기 Refresh 시도 -> 403 ACCOUNT_WITHDRAWN
        mockMvc.perform(post("/api/v1/auth/token/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "refreshToken", loginB.get("tokens").get("refreshToken").asString()
                ))))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("ACCOUNT_WITHDRAWN"));
    }

    @Test
    void 동일_회원의_일반_로그인과_카카오_로그인이_동시에_요청되면_분산락과_CAS로_단일_세션만_보장한다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev6", "01082001006", "ci-single-dev-6", "Pass1234!", "kakao-single-6", MemberStatus.ACTIVE
        );
        when(kakaoOAuthClient.fetchKakaoUserId("kakao-code-race", "app://callback")).thenReturn("kakao-single-6");

        CyclicBarrier barrier = new CyclicBarrier(2);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<MvcResult> localFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/auth/login")
                        .header("X-Device-Id", "device-race-a")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                            "loginId", "singledev6",
                            "password", "Pass1234!"
                        ))))
                    .andReturn();
            });
            Future<MvcResult> kakaoFuture = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/auth/kakao/login")
                        .header("X-Device-Id", "device-race-b")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                            "authorizationCode", "kakao-code-race",
                            "redirectUri", "app://callback"
                        ))))
                    .andReturn();
            });

            MvcResult localRes = localFuture.get(15, TimeUnit.SECONDS);
            MvcResult kakaoRes = kakaoFuture.get(15, TimeUnit.SECONDS);

            int localStatus = localRes.getResponse().getStatus();
            int kakaoStatus = kakaoRes.getResponse().getStatus();
            assertThat(localStatus).isIn(200, 503);
            assertThat(kakaoStatus).isIn(200, 503);
            assertThat(List.of(localStatus, kakaoStatus)).contains(200);

            Map<Object, Object> stored = stringRedisTemplate.opsForHash().entries("session:" + member.getSn());
            assertThat(stored).containsEntry("tokenType", "USER");
            String finalSid = (String) stored.get("sid");

            if (localStatus == 200 && kakaoStatus == 200) {
                JsonNode localBody = jsonMapper.readTree(localRes.getResponse().getContentAsString());
                JsonNode kakaoBody = jsonMapper.readTree(kakaoRes.getResponse().getContentAsString());
                String localSid = SignedJWT.parse(localBody.get("tokens").get("accessToken").asString())
                    .getJWTClaimsSet().getStringClaim("sid");
                String kakaoSid = SignedJWT.parse(kakaoBody.get("tokens").get("accessToken").asString())
                    .getJWTClaimsSet().getStringClaim("sid");
                assertThat(localSid).isNotEqualTo(kakaoSid);
                assertThat(finalSid).isIn(localSid, kakaoSid);

                String winnerRefresh = finalSid.equals(localSid)
                    ? localBody.get("tokens").get("refreshToken").asString()
                    : kakaoBody.get("tokens").get("refreshToken").asString();
                String loserRefresh = finalSid.equals(localSid)
                    ? kakaoBody.get("tokens").get("refreshToken").asString()
                    : localBody.get("tokens").get("refreshToken").asString();

                // 패자 세션 Refresh는 SESSION_REPLACED, 승자 세션 Refresh는 200 OK
                mockMvc.perform(post("/api/v1/auth/token/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("refreshToken", loserRefresh))))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("SESSION_REPLACED"));
                mockMvc.perform(post("/api/v1/auth/token/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("refreshToken", winnerRefresh))))
                    .andExpect(status().isOk());
                assertThat(outboxEventsFor(member.getSn()))
                    .extracting(OutboxEvent::getEventType)
                    .containsExactly(UserEvents.SESSION_REPLACED);
            } else {
                MvcResult winner = localStatus == 200 ? localRes : kakaoRes;
                MvcResult loser = localStatus == 503 ? localRes : kakaoRes;
                JsonNode winnerBody = jsonMapper.readTree(winner.getResponse().getContentAsString());
                JsonNode loserBody = jsonMapper.readTree(loser.getResponse().getContentAsString());
                assertThat(loserBody.get("code").asString()).isEqualTo("UPSTREAM_UNAVAILABLE");

                String winnerSid = SignedJWT.parse(winnerBody.get("tokens").get("accessToken").asString())
                    .getJWTClaimsSet().getStringClaim("sid");
                assertThat(finalSid).isEqualTo(winnerSid);
                assertThat(outboxEventsFor(member.getSn())).isEmpty();

                mockMvc.perform(post("/api/v1/auth/token/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of(
                            "refreshToken", winnerBody.get("tokens").get("refreshToken").asString()
                        ))))
                    .andExpect(status().isOk());
            }
        }
    }

    @Test
    void 회원_생애주기_락이_선점된_상태에서_로그인_요청은_503으로_거절되고_기존_세션과_이벤트를_보존한다() throws Exception {
        Member member = saveMemberWithLocalAndKakao(
            "singledev7", "01082001007", "ci-single-dev-7", "Pass1234!", "kakao-single-7", MemberStatus.ACTIVE
        );
        when(kakaoOAuthClient.fetchKakaoUserId("kakao-code-lock", "app://callback")).thenReturn("kakao-single-7");

        JsonNode loginA = performLocalLogin("singledev7", "Pass1234!", "device-lock-a", "trace-single-7a");
        String sidA = SignedJWT.parse(loginA.get("tokens").get("accessToken").asString())
            .getJWTClaimsSet().getStringClaim("sid");

        String lockToken = "preempted-lock-token";
        assertThat(memberSessionRepository.acquireMemberLifecycleLock(
            member.getSn(), lockToken, Duration.ofSeconds(15)
        )).isTrue();
        try {
            mockMvc.perform(post("/api/v1/auth/kakao/login")
                    .header("X-Device-Id", "device-lock-b")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(jsonMapper.writeValueAsString(Map.of(
                        "authorizationCode", "kakao-code-lock",
                        "redirectUri", "app://callback"
                    ))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_UNAVAILABLE"));
        } finally {
            memberSessionRepository.releaseMemberLifecycleLock(member.getSn(), lockToken);
        }

        assertValkeySession(member.getSn(), sidA, "USER", "device-lock-a");
        assertThat(outboxEventsFor(member.getSn())).isEmpty();
    }

    private List<OutboxEvent> outboxEventsFor(Long memberSn) {
        String key = String.valueOf(memberSn);
        return outboxEventRepository.findAll().stream()
            .filter(event -> key.equals(event.getMessageKey()))
            .toList();
    }

    private JsonNode performLocalLogin(String loginId, String password, String deviceId, String traceId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                .header("X-Device-Id", deviceId)
                .header("X-Trace-Id", traceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "loginId", loginId,
                    "password", password
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    private JsonNode performKakaoLogin(String authCode, String deviceId, String traceId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/kakao/login")
                .header("X-Device-Id", deviceId)
                .header("X-Trace-Id", traceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "authorizationCode", authCode,
                    "redirectUri", "app://callback"
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    private String issuePasswordVerificationToken(Long memberSn, String currentPassword, String purpose) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/me/password/verifications")
                .header("X-User-Id", String.valueOf(memberSn))
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(Map.of(
                    "password", currentPassword,
                    "purpose", purpose
                ))))
            .andExpect(status().isOk())
            .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString()).get("verificationToken").asString();
    }

    private void assertValkeySession(Long memberSn, String expectedSid, String expectedTokenType, String expectedDeviceId) {
        Map<Object, Object> entries = stringRedisTemplate.opsForHash().entries("session:" + memberSn);
        assertThat(entries)
            .containsEntry("sid", expectedSid)
            .containsEntry("tokenType", expectedTokenType)
            .containsEntry("deviceId", expectedDeviceId)
            .containsKey("refreshTokenHash");
    }

    private Member saveMemberWithLocalAndKakao(
        String loginId, String phone, String ci, String rawPassword, String kakaoUserId, MemberStatus status
    ) {
        Member member = Member.builder()
            .rlnm("김테스트")
            .brdt(LocalDate.of(1995, 5, 10))
            .telnoEnc(piiCryptoService.encryptPhone(phone))
            .telnoHash(piiCryptoService.hashPhone(phone))
            .ciHash(piiCryptoService.hashCi(ci))
            .sttsCd(status)
            .build();
        if (status == MemberStatus.ACTIVE) {
            ReflectionTestUtils.setField(member, "pinHash", passwordEncoder.encode("258147"));
        }
        member = memberRepository.save(member);
        memberCredentialRepository.save(MemberCredential.builder()
            .mbrSn(member.getSn())
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(loginId)
            .pswdHash(passwordEncoder.encode(rawPassword))
            .build());
        if (kakaoUserId != null) {
            memberCredentialRepository.save(MemberCredential.builder()
                .mbrSn(member.getSn())
                .certTypeCd(CredentialType.KAKAO)
                .offrMbrNo(kakaoUserId)
                .build());
        }
        return member;
    }
}
