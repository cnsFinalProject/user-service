package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.user.client.ContractClient;
import com.br.user.dto.ActiveContractsResponse;
import com.br.user.dto.OpenContractItem;
import com.br.user.dto.PinApprovalPurpose;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsCode;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.PinApprovalTokenRepository;
import com.br.user.repository.TermsAgreementRepository;
import com.br.user.service.PiiCryptoService;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
@DisplayName("내 정보·카카오 연동·비밀번호·PIN·탈퇴 MariaDB·Valkey 통합 및 동시성 검증")
class MyInfoAndWithdrawalIntegrationTest {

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
    private MemberRepository memberRepository;

    @Autowired
    private MemberCredentialRepository memberCredentialRepository;

    @Autowired
    private MemberBankAccountRepository memberBankAccountRepository;

    @Autowired
    private TermsAgreementRepository termsAgreementRepository;

    @Autowired
    private MemberSessionRepository memberSessionRepository;

    @Autowired
    private PinApprovalTokenRepository pinApprovalTokenRepository;

    @Autowired
    private PiiCryptoService piiCryptoService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private ContractClient contractClient;

    @Test
    void 카카오_연동_후_로그인하면_카카오_인증수단과_단일_기기_세션만_갱신한다() throws Exception {
        Long memberSn = saveActiveMember("kakaologin", "01000009001", "ci-kakao-1", "Pass1234!", "258147").getSn();
        Instant now = Instant.now();
        memberSessionRepository.saveSession(
            memberSn, "sid-kakao-link-1", "rt-hash", "USER", now.plus(Duration.ofDays(1)), now
        );
        String body = """
            {"authorizationCode":"mock-kakao-code","redirectUri":"app://callback"}
            """;
        mockMvc.perform(post("/api/v1/auth/kakao/login").contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("KAKAO_NOT_LINKED"));
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", memberSn).header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-kakao-link-1")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.kakaoLinked").value(true));

        MemberCredential linked = memberCredentialRepository.findByMbrSnAndCertTypeCd(memberSn, CredentialType.KAKAO)
            .orElseThrow();
        assertThat(linked.getOffrMbrNo()).matches("[1-9][0-9]*");
        assertThat(linked.getLgnId()).isNull();
        assertThat(linked.getPswdHash()).isNull();
        assertThat(linked.getLastLgnDt()).isNull();

        for (String device : List.of("device-a", "device-b")) {
            mockMvc.perform(post("/api/v1/auth/kakao/login").header("X-Device-Id", device)
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokens.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokens.refreshToken").isNotEmpty())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.nextStep").value("NONE"))
                .andExpect(jsonPath("$.replacedOtherDevice").value(device.equals("device-b")));
            var session = memberSessionRepository.findSession(memberSn).orElseThrow();
            assertThat(session.deviceId()).isEqualTo(device);
            assertThat(session.tokenType()).isEqualTo("USER");
        }
        assertThat(memberCredentialRepository.findById(linked.getSn()).orElseThrow().getLastLgnDt()).isNotNull();
        assertThat(memberCredentialRepository.findByMbrSnAndCertTypeCd(memberSn, CredentialType.LOCAL)
            .orElseThrow().getLastLgnDt()).isNull();
    }

    @Test
    void 같은_카카오_번호를_다른_회원에게_연동하거나_한_회원이_다시_연동하면_409다() throws Exception {
        Long owner = saveActiveMember("kakaoowner", "01000009002", "ci-kakao-2", "Pass1234!", "258147").getSn();
        Long other = saveActiveMember("kakaoother", "01000009003", "ci-kakao-3", "Pass1234!", "258147").getSn();
        Instant now = Instant.now();
        memberSessionRepository.saveSession(owner, "sid-owner", "rt-hash", "USER", now.plus(Duration.ofDays(1)), now);
        memberSessionRepository.saveSession(other, "sid-other", "rt-hash", "USER", now.plus(Duration.ofDays(1)), now);
        String body = """
            {"authorizationCode":"mock-kakao-duplicate","redirectUri":"app://callback"}
            """;
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", owner).header("X-User-Role", "USER").header("X-Session-Id", "sid-owner")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isOk());

        // 다른 회원은 사전 검사를 통과하므로 실제 DB의 제공자 회원번호 유일 제약에 걸린다.
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", other).header("X-User-Role", "USER").header("X-Session-Id", "sid-other")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("KAKAO_ALREADY_LINKED"));
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", owner).header("X-User-Role", "USER").header("X-Session-Id", "sid-owner")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("KAKAO_ALREADY_LINKED"));

        assertThat(memberCredentialRepository.existsByMbrSnAndCertTypeCd(other, CredentialType.KAKAO)).isFalse();
        assertThat(memberCredentialRepository.existsByMbrSnAndCertTypeCd(owner, CredentialType.KAKAO)).isTrue();
    }

    @Test
    void 세션이_교체되거나_로그아웃된_상태에서는_카카오_연동이_401로_차단된다() throws Exception {
        Long memberSn = saveActiveMember("kakaosess", "01000009004", "ci-kakao-4", "Pass1234!", "258147").getSn();
        Instant now = Instant.now();
        memberSessionRepository.saveSession(
            memberSn, "sid-active-new", "rt-hash", "USER", now.plus(Duration.ofDays(1)), now
        );
        String body = """
            {"authorizationCode":"mock-kakao-stale","redirectUri":"app://callback"}
            """;

        // 다른 기기 로그인으로 교체된 이전 세션 ID 요청은 401 거절
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", memberSn).header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-stale-old")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        // 로그아웃 후 세션 삭제 상태에서도 401 거절
        mockMvc.perform(post("/api/v1/auth/logout")
                .header("X-User-Id", memberSn).header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-active-new"))
            .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/me/social/kakao")
                .header("X-User-Id", memberSn).header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-active-new")
                .contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        assertThat(memberCredentialRepository.existsByMbrSnAndCertTypeCd(memberSn, CredentialType.KAKAO)).isFalse();
    }

    @Test
    void API_USR_19_ACTIVE와_PENDING_회원의_내_정보를_실제_DB_기준으로_조회한다() throws Exception {
        Member active = saveActiveMember("meactive1", "01071001001", "ci-me-active-1", "Pass1234!", "258147");
        savePrimaryAccount(active.getSn(), "901", "9011234567123", "199090000000000000000001");

        mockMvc.perform(get("/api/v1/me")
                .header("X-User-Id", String.valueOf(active.getSn()))
                .header("X-User-Role", "USER"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.userId").value(active.getSn()))
            .andExpect(jsonPath("$.loginId").value("meactive1"))
            .andExpect(jsonPath("$.status").value("ACTIVE"))
            .andExpect(jsonPath("$.nextStep").value("NONE"))
            .andExpect(jsonPath("$.phoneMasked").value("010-****-1001"))
            .andExpect(jsonPath("$.primaryAccount.bankCode").value("901"))
            .andExpect(jsonPath("$.primaryAccount.bankName").value("모의은행 A"))
            .andExpect(jsonPath("$.primaryAccount.maskedNumber").value("901-***-***123"))
            .andExpect(jsonPath("$.pinSet").value(true))
            .andExpect(jsonPath("$.pinLocked").value(false));

        Member pending = memberRepository.save(Member.builder()
            .rlnm("홍대기")
            .brdt(LocalDate.of(1998, 5, 20))
            .telnoEnc(piiCryptoService.encryptPhone("01071001002"))
            .telnoHash(piiCryptoService.hashPhone("01071001002"))
            .ciHash(piiCryptoService.hashCi("ci-me-pending-1"))
            .sttsCd(MemberStatus.PENDING)
            .build());

        mockMvc.perform(get("/api/v1/me")
                .header("X-User-Id", String.valueOf(pending.getSn()))
                .header("X-User-Role", "ONBOARDING"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PENDING"))
            .andExpect(jsonPath("$.nextStep").value("ACCOUNT"))
            .andExpect(jsonPath("$.primaryAccount").doesNotExist())
            .andExpect(jsonPath("$.pinSet").value(false));
    }

    @Test
    void API_USR_24_21_비밀번호_확인_토큰_2개_발급후_변경시_현재세션은_유지되고_나머지_토큰은_무효화된다() throws Exception {
        Member member = saveActiveMember("pwchg1", "01071002001", "ci-pwchg-1", "OldPass1!", "258147");
        Instant now = Instant.now();
        memberSessionRepository.saveSession(
            member.getSn(), "sid-current", "rt-hash", "USER", now.plus(Duration.ofDays(1)), now
        );

        String token1 = issuePasswordToken(member.getSn(), "OldPass1!", "CHANGE_PASSWORD");
        String token2 = issuePasswordToken(member.getSn(), "OldPass1!", "CHANGE_PASSWORD");

        // 이전 기기 SID 요청은 401 거절되며 정상 세션을 삭제하지 않는다
        mockMvc.perform(put("/api/v1/me/password")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-stale-old")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "%s", "newPassword": "newpass123!", "newPasswordConfirm": "newpass123!"}
                    """.formatted(token1)))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertThat(memberSessionRepository.findSession(member.getSn())).isPresent();

        // 현재 SID로 token1 사용해 비밀번호 변경 성공 (204, 현재 세션 유지)
        mockMvc.perform(put("/api/v1/me/password")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-current")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "%s", "newPassword": "newpass123!", "newPasswordConfirm": "newpass123!"}
                    """.formatted(token1)))
            .andExpect(status().isNoContent());

        assertThat(memberSessionRepository.findSession(member.getSn()))
            .isPresent()
            .get()
            .extracting(MemberSessionRepository.SessionSnapshot::sid)
            .isEqualTo("sid-current");

        MemberCredential updatedCred = memberCredentialRepository
            .findByMbrSnAndCertTypeCd(member.getSn(), CredentialType.LOCAL)
            .orElseThrow();
        assertThat(passwordEncoder.matches("newpass123!", updatedCred.getPswdHash())).isTrue();

        // 비밀번호 변경 커밋 후 세대 증가로 인해 남아 있던 token2는 무효화된다
        mockMvc.perform(put("/api/v1/me/password")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-current")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "%s", "newPassword": "another99!", "newPasswordConfirm": "another99!"}
                    """.formatted(token2)))
            .andExpect(status().isUnprocessableContent())
            .andExpect(jsonPath("$.code").value("VERIFICATION_TOKEN_INVALID"));
    }

    @Test
    void API_USR_23_동일_CHANGE_PIN_토큰_동시_요청시_1건만_성공하고_기존_승인_토큰도_모두_무효화된다() throws Exception {
        Member member = saveActiveMember("pinchg1", "01071003001", "ci-pinchg-1", "Pass1234!", "258147");

        // CHANGE_PIN 승인 토큰 + 별도 DISBURSE 승인 토큰 발급
        MvcResult changePinRes = mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"pin": "258147", "purpose": "CHANGE_PIN"}
                    """))
            .andExpect(status().isOk())
            .andReturn();
        String changePinToken = jsonMapper.readTree(changePinRes.getResponse().getContentAsString())
            .get("approvalToken").asString();

        MvcResult disburseRes = mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"pin": "258147", "purpose": "DISBURSE", "targetId": 99}
                    """))
            .andExpect(status().isOk())
            .andReturn();
        String disburseToken = jsonMapper.readTree(disburseRes.getResponse().getContentAsString())
            .get("approvalToken").asString();

        // 동일 CHANGE_PIN 토큰으로 2-스레드 동시 요청
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> task = () -> {
                ready.countDown();
                start.await();
                return mockMvc.perform(patch("/api/v1/me/pin")
                        .header("X-User-Id", String.valueOf(member.getSn()))
                        .header("X-User-Role", "USER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"approvalToken": "%s", "pin": "369258", "pinConfirm": "369258"}
                            """.formatted(changePinToken)))
                    .andReturn()
                    .getResponse()
                    .getStatus();
            };
            Future<Integer> f1 = pool.submit(task);
            Future<Integer> f2 = pool.submit(task);
            ready.await();
            start.countDown();

            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).contains(204);
            assertThat(statuses.stream().filter(s -> s == 204).count()).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }

        Member updated = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(passwordEncoder.matches("369258", updated.getPinHash())).isTrue();

        // PIN 변경 직후 세대 증가로 기존 DISBURSE 승인 토큰은 무효화되어야 한다
        PinApprovalTokenRepository.ConsumeResult disburseConsume = pinApprovalTokenRepository.consume(
            member.getSn(), disburseToken, PinApprovalPurpose.DISBURSE, 99L,
            "op-after-pin-change", Instant.now(), Duration.ofMinutes(10)
        );
        assertThat(disburseConsume.valid()).isFalse();
        assertThat(disburseConsume.reason()).isEqualTo("TOKEN_REVOKED");
    }

    @Test
    void API_USR_22_진행중_계약이_있으면_409로_막고_계약_종료후_탈퇴시_상태_동의_세션정리가_완료된다() throws Exception {
        Member member = saveActiveMember("withdraw1", "01071004001", "ci-withdraw-1", "Pass1234!", "258147");
        Instant now = Instant.now();
        memberSessionRepository.saveSession(
            member.getSn(), "sid-w-1", "rt-hash", "USER", now.plus(Duration.ofDays(1)), now
        );

        String withdrawToken = issuePasswordToken(member.getSn(), "Pass1234!", "WITHDRAW");

        // 1단계: 진행 중 계약 1건 존재 → 409 WITHDRAWAL_BLOCKED (토큰 미소비, 회원 ACTIVE 유지)
        when(contractClient.findActiveContracts(member.getSn())).thenReturn(
            new ActiveContractsResponse(1, List.of(new OpenContractItem(501L, "BR-2026-0501", "REPAYING")))
        );
        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-w-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "%s", "retentionConsent": true}
                    """.formatted(withdrawToken)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("WITHDRAWAL_BLOCKED"))
            .andExpect(jsonPath("$.details.openContracts[0].contractId").value(501));

        assertThat(memberRepository.findById(member.getSn()).orElseThrow().getSttsCd())
            .isEqualTo(MemberStatus.ACTIVE);

        // 2단계: 진행 중 계약 0건 → 동일 토큰으로 탈퇴 204 성공
        when(contractClient.findActiveContracts(member.getSn())).thenReturn(
            new ActiveContractsResponse(0, List.of())
        );
        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-w-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "%s", "retentionConsent": true}
                    """.formatted(withdrawToken)))
            .andExpect(status().isNoContent());

        Member withdrawn = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(withdrawn.getSttsCd()).isEqualTo(MemberStatus.WITHDRAWN);
        assertThat(withdrawn.getWhdwlDt()).isNotNull();
        assertThat(withdrawn.getPinHash()).isNull();
        assertThat(memberSessionRepository.findSession(member.getSn())).isEmpty();
        assertThat(termsAgreementRepository.findAll().stream()
            .anyMatch(t -> t.getMbrSn().equals(member.getSn())
                && t.getTrmsCd() == TermsCode.WITHDRAW_RETENTION
                && t.isAgreYn())).isTrue();

        // 탈퇴 후 GET /api/v1/me는 401 반환
        mockMvc.perform(get("/api/v1/me")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    private String issuePasswordToken(Long memberSn, String password, String purpose) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/me/password/verifications")
                .header("X-User-Id", String.valueOf(memberSn))
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"password": "%s", "purpose": "%s"}
                    """.formatted(password, purpose)))
            .andExpect(status().isOk())
            .andReturn();
        JsonNode node = jsonMapper.readTree(result.getResponse().getContentAsString());
        return node.get("verificationToken").asString();
    }

    private Member saveActiveMember(
        String loginId,
        String phone,
        String ci,
        String rawPassword,
        String rawPin
    ) {
        Member member = Member.builder()
            .rlnm("홍길동")
            .brdt(LocalDate.of(1999, 4, 15))
            .telnoEnc(piiCryptoService.encryptPhone(phone))
            .telnoHash(piiCryptoService.hashPhone(phone))
            .ciHash(piiCryptoService.hashCi(ci))
            .sttsCd(MemberStatus.ACTIVE)
            .build();
        ReflectionTestUtils.setField(member, "pinHash", passwordEncoder.encode(rawPin));
        Member saved = memberRepository.save(member);

        memberCredentialRepository.save(MemberCredential.builder()
            .mbrSn(saved.getSn())
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(loginId)
            .pswdHash(passwordEncoder.encode(rawPassword))
            .build());
        return saved;
    }

    private void savePrimaryAccount(Long memberSn, String bankCode, String accountNo, String fintechUseNum) {
        memberBankAccountRepository.save(MemberBankAccount.builder()
            .mbrSn(memberSn)
            .bankCd(bankCode)
            .bacntNoEnc(piiCryptoService.encryptAccountNumber(accountNo))
            .bacntNoHash(piiCryptoService.hashAccountNumber(accountNo))
            .dpstrNm("홍길동")
            .fntcUtztnNo(fintechUseNum)
            .rprsYn(true)
            .sttsCd(MemberBankAccountStatus.ACTIVE)
            .build());
    }
}
