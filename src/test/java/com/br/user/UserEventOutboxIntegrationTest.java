package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.event.EventHeaders;
import com.br.common.event.OutboxEvent;
import com.br.common.event.OutboxEventRepository;
import com.br.common.event.OutboxRelay;
import com.br.user.client.ContractClient;
import com.br.user.dto.ActiveContractsResponse;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.entity.TermsCode;
import com.br.user.event.PinLockedEventPublisher;
import com.br.user.event.UserEvents;
import com.br.user.event.UserWithdrawnEventPublisher;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.MemberSessionRepository;
import com.br.user.repository.TermsAgreementRepository;
import com.br.user.service.MemberWithdrawalPersistenceService;
import com.br.user.service.PiiCryptoService;
import com.br.user.service.PinApprovalPersistenceService;
import com.br.user.service.PinApprovalPersistenceService.OutcomeType;
import com.br.user.service.PinApprovalPersistenceService.PinVerificationOutcome;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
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
@DisplayName("WBS 3.2.7 회원 이벤트 Outbox (EVT-11~14) MariaDB·Valkey·OutboxRelay 통합 검증")
class UserEventOutboxIntegrationTest {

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
    private TermsAgreementRepository termsAgreementRepository;

    @Autowired
    private MemberSessionRepository memberSessionRepository;

    @MockitoSpyBean
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxRelay outboxRelay;

    @Autowired
    private MemberWithdrawalPersistenceService withdrawalPersistenceService;

    @Autowired
    private PinApprovalPersistenceService pinApprovalPersistenceService;

    @Autowired
    private UserWithdrawnEventPublisher userWithdrawnEventPublisher;

    @Autowired
    private PinLockedEventPublisher pinLockedEventPublisher;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PiiCryptoService piiCryptoService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private ContractClient contractClient;

    @MockitoBean
    private KafkaTemplate<String, String> kafkaTemplate;

    @BeforeEach
    void setUp() {
        reset(kafkaTemplate, contractClient, outboxEventRepository);
        outboxEventRepository.deleteAll();
        when(kafkaTemplate.send(any(ProducerRecord.class)))
            .thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void API_USR_13_로그아웃시_EVT_11_아웃박스_저장과_traceId_전파_및_릴레이_발행을_검증한다() throws Exception {
        Member member = saveActiveMember("outboxlogout1", "01081001001", "ci-outbox-logout-1", "Pass1234!");
        Instant now = Instant.now();
        memberSessionRepository.replaceSessionCas(
            member.getSn(), "", "sid-logout-1", "rt-hash-1", "USER", "device-logout-1", now.plus(Duration.ofDays(1)), now
        );

        String traceId = "trace-evt11-logout-001";
        mockMvc.perform(post("/api/v1/auth/logout")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-logout-1")
                .header("X-Device-Id", "device-logout-1")
                .header("X-Trace-Id", traceId))
            .andExpect(status().isNoContent());

        List<OutboxEvent> saved = outboxEventRepository.findAll();
        assertThat(saved).hasSize(1);
        OutboxEvent outbox = saved.getFirst();
        assertThat(outbox.getEventType()).isEqualTo(UserEvents.USER_LOGGED_OUT);
        assertThat(outbox.getMessageKey()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(outbox.getTraceId()).isEqualTo(traceId);

        JsonNode payload = jsonMapper.readTree(outbox.getPayload());
        assertThat(payload.size()).isEqualTo(3);
        assertThat(payload.get("userId").asLong()).isEqualTo(member.getSn());
        assertThat(payload.get("deviceId").asString()).isEqualTo("device-logout-1");
        assertThat(payload.get("sessionId").asString()).isEqualTo("sid-logout-1");

        // Flyway V4 등록자·수정자 기본값 제약 확인
        String rgtr = jdbcTemplate.queryForObject(
            "SELECT frst_rgtr_id FROM tb_otbx_evt_t WHERE sn = ?", String.class, outbox.getId()
        );
        assertThat(rgtr).isEqualTo("SVC:user-service");

        int sent = outboxRelay.publishPending();
        assertThat(sent).isEqualTo(1);

        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        ProducerRecord<String, String> record = captor.getValue();
        assertThat(record.topic()).isEqualTo("user-logged-out");
        assertThat(record.key()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(headerValue(record, EventHeaders.EVENT_ID)).isEqualTo(outbox.getEventId());
        assertThat(headerValue(record, EventHeaders.TRACE_ID)).isEqualTo(traceId);

        String statusAfter = jdbcTemplate.queryForObject(
            "SELECT stts_cd FROM tb_otbx_evt_t WHERE sn = ?", String.class, outbox.getId()
        );
        Object publishedAt = jdbcTemplate.queryForObject(
            "SELECT pstg_dt FROM tb_otbx_evt_t WHERE sn = ?", Object.class, outbox.getId()
        );
        assertThat(statusAfter).isEqualTo("PUBLISHED");
        assertThat(publishedAt).isNotNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void API_USR_11_다른_기기_로그인시_EVT_12_아웃박스_저장과_명세_필드_정합성을_검증한다() throws Exception {
        Member member = saveActiveMember("outboxlogin1", "01081002001", "ci-outbox-login-1", "Pass1234!");
        Instant now = Instant.now();
        memberSessionRepository.replaceSessionCas(
            member.getSn(), "", "sid-old-device", "rt-hash-old", "USER", "device-old", now.plus(Duration.ofDays(1)), now
        );

        String traceId = "trace-evt12-replace-001";
        mockMvc.perform(post("/api/v1/auth/login")
                .header("X-Device-Id", "device-new")
                .header("X-Trace-Id", traceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"loginId": "outboxlogin1", "password": "Pass1234!"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.replacedOtherDevice").value(true));

        List<OutboxEvent> saved = outboxEventRepository.findAll();
        assertThat(saved).hasSize(1);
        OutboxEvent outbox = saved.getFirst();
        assertThat(outbox.getEventType()).isEqualTo(UserEvents.SESSION_REPLACED);
        assertThat(outbox.getMessageKey()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(outbox.getTraceId()).isEqualTo(traceId);

        JsonNode payload = jsonMapper.readTree(outbox.getPayload());
        assertThat(payload.size()).isEqualTo(4);
        assertThat(payload.get("userId").asLong()).isEqualTo(member.getSn());
        assertThat(payload.get("oldDeviceId").asString()).isEqualTo("device-old");
        assertThat(payload.get("oldSessionId").asString()).isEqualTo("sid-old-device");
        assertThat(payload.get("newDeviceId").asString()).isEqualTo("device-new");
        assertThat(payload.has("newSessionId")).isFalse();

        assertThat(outboxRelay.publishPending()).isEqualTo(1);
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        assertThat(captor.getValue().topic()).isEqualTo("session-replaced");
        assertThat(captor.getValue().key()).isEqualTo(String.valueOf(member.getSn()));
    }

    @Test
    @SuppressWarnings("unchecked")
    void API_USR_22_회원_탈퇴시_상태전환_동의_EVT_13_아웃박스가_원자_커밋된다() throws Exception {
        Member member = saveActiveMember("outboxwithdraw1", "01081003001", "ci-outbox-withdraw-1", "Pass1234!");
        Instant now = Instant.now();
        memberSessionRepository.saveSession(
            member.getSn(), "sid-withdraw-1", "rt-hash-w", "USER", now.plus(Duration.ofDays(1)), now
        );
        when(contractClient.findActiveContracts(member.getSn()))
            .thenReturn(new ActiveContractsResponse(0, List.of()));

        MvcResult verifyResult = mockMvc.perform(post("/api/v1/me/password/verifications")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"password": "Pass1234!", "purpose": "WITHDRAW"}
                    """))
            .andExpect(status().isOk())
            .andReturn();
        String verificationToken = jsonMapper.readTree(verifyResult.getResponse().getContentAsString())
            .get("verificationToken").asString();

        String traceId = "trace-evt13-withdraw-001";
        mockMvc.perform(post("/api/v1/me/withdrawal")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Session-Id", "sid-withdraw-1")
                .header("X-Trace-Id", traceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"verificationToken": "%s", "retentionConsent": true}
                    """.formatted(verificationToken)))
            .andExpect(status().isNoContent());

        Member withdrawn = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(withdrawn.getSttsCd()).isEqualTo(MemberStatus.WITHDRAWN);
        assertThat(termsAgreementRepository.findAll().stream()
            .anyMatch(t -> t.getMbrSn().equals(member.getSn())
                && t.getTrmsCd() == TermsCode.WITHDRAW_RETENTION
                && t.isAgreYn())).isTrue();

        List<OutboxEvent> saved = outboxEventRepository.findAll();
        assertThat(saved).hasSize(1);
        OutboxEvent outbox = saved.getFirst();
        assertThat(outbox.getEventType()).isEqualTo(UserEvents.USER_WITHDRAWN);
        assertThat(outbox.getMessageKey()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(outbox.getTraceId()).isEqualTo(traceId);

        JsonNode payload = jsonMapper.readTree(outbox.getPayload());
        assertThat(payload.size()).isEqualTo(1);
        assertThat(payload.get("userId").asLong()).isEqualTo(member.getSn());

        assertThat(outboxRelay.publishPending()).isEqualTo(1);
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        assertThat(captor.getValue().topic()).isEqualTo("user-withdrawn");
        assertThat(captor.getValue().key()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(headerValue(captor.getValue(), EventHeaders.TRACE_ID)).isEqualTo(traceId);
    }

    @Test
    void 탈퇴_트랜잭션이_롤백되면_EVT_13_아웃박스도_함께_롤백된다() {
        Member member = saveActiveMember("outboxrollback1", "01081004001", "ci-outbox-rollback-1", "Pass1234!");

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            withdrawalPersistenceService.withdrawMemberWithConsent(member.getSn(), Instant.now());
            assertThat(outboxEventRepository.count()).isEqualTo(1);
            throw new IllegalStateException("강제 롤백");
        })).isInstanceOf(IllegalStateException.class);

        Member reloaded = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(reloaded.getSttsCd()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(outboxEventRepository.count()).isZero();
    }

    @Test
    void EVT_13_발행기를_트랜잭션_밖에서_호출하면_예외가_발생하고_저장되지_않는다() {
        assertThatThrownBy(() -> userWithdrawnEventPublisher.publishUserWithdrawn(999L, Instant.now()))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(outboxEventRepository.count()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void API_USR_09_PIN_5회_실패시_잠금과_EVT_14_아웃박스가_원자_커밋되고_재시도시_중복_발행되지_않는다() throws Exception {
        Member member = saveActiveMember("outboxpinlock1", "01081005001", "ci-outbox-pinlock-1", "Pass1234!");

        String wrongPinBody = """
            {"pin": "999999", "purpose": "DISBURSE", "targetId": 55}
            """;

        for (int attempt = 1; attempt <= 4; attempt++) {
            mockMvc.perform(post("/api/v1/me/pin/approvals")
                    .header("X-User-Id", String.valueOf(member.getSn()))
                    .header("X-User-Role", "USER")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(wrongPinBody))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("PIN_MISMATCH"));
        }
        assertThat(outboxEventRepository.count()).isZero();

        String traceId = "trace-evt14-pinlock-001";
        mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Trace-Id", traceId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(wrongPinBody))
            .andExpect(status().isLocked())
            .andExpect(jsonPath("$.code").value("PIN_LOCKED"));

        Member locked = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(locked.getPinFailCnt()).isEqualTo(5);
        assertThat(locked.getPinLckDt()).isNotNull();

        List<OutboxEvent> saved = outboxEventRepository.findAll();
        assertThat(saved).hasSize(1);
        OutboxEvent outbox = saved.getFirst();
        assertThat(outbox.getEventType()).isEqualTo(UserEvents.PIN_LOCKED);
        assertThat(outbox.getMessageKey()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(outbox.getTraceId()).isEqualTo(traceId);

        JsonNode payload = jsonMapper.readTree(outbox.getPayload());
        assertThat(payload.size()).isEqualTo(1);
        assertThat(payload.get("userId").asLong()).isEqualTo(member.getSn());

        // 6회차 재시도: 이미 잠긴 상태이므로 EVT-14가 중복 저장되지 않는다
        mockMvc.perform(post("/api/v1/me/pin/approvals")
                .header("X-User-Id", String.valueOf(member.getSn()))
                .header("X-User-Role", "USER")
                .header("X-Trace-Id", "trace-evt14-pinlock-retry")
                .contentType(MediaType.APPLICATION_JSON)
                .content(wrongPinBody))
            .andExpect(status().isLocked())
            .andExpect(jsonPath("$.code").value("PIN_LOCKED"));
        assertThat(outboxEventRepository.count()).isEqualTo(1);

        assertThat(outboxRelay.publishPending()).isEqualTo(1);
        ArgumentCaptor<ProducerRecord<String, String>> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        assertThat(captor.getValue().topic()).isEqualTo("pin-locked");
        assertThat(captor.getValue().key()).isEqualTo(String.valueOf(member.getSn()));
        assertThat(headerValue(captor.getValue(), EventHeaders.TRACE_ID)).isEqualTo(traceId);
    }

    @Test
    void EVT_14_발행기를_트랜잭션_밖에서_호출하면_예외가_발생하고_저장되지_않는다() {
        assertThatThrownBy(() -> pinLockedEventPublisher.publishPinLocked(999L, Instant.now()))
            .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(outboxEventRepository.count()).isZero();
    }

    @Test
    void EVT_14_아웃박스_저장_실패시_PIN_잠금도_함께_롤백된다() throws Exception {
        Member member = saveActiveMember("outboxpinrollback1", "01081006001", "ci-outbox-pinrollback-1", "Pass1234!");
        jdbcTemplate.update("UPDATE tb_mbr_m SET pin_fail_cnt = 4, pin_lck_dt = NULL WHERE sn = ?", member.getSn());

        doThrow(new RuntimeException("Outbox 저장 장애"))
            .when(outboxEventRepository).save(any(OutboxEvent.class));

        try {
            mockMvc.perform(post("/api/v1/me/pin/approvals")
                    .header("X-User-Id", String.valueOf(member.getSn()))
                    .header("X-User-Role", "USER")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"pin": "999999", "purpose": "DISBURSE", "targetId": 55}
                        """))
                .andExpect(status().isInternalServerError());
        } finally {
            reset(outboxEventRepository);
        }

        Member reloaded = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(reloaded.getPinFailCnt()).isEqualTo(4);
        assertThat(reloaded.getPinLckDt()).isNull();
        assertThat(outboxEventRepository.count()).isZero();
    }

    @Test
    void PIN_4회_실패_상태에서_동시_5회차_오입력_경합시_EVT_14가_정확히_1건만_저장된다() throws Exception {
        Member member = saveActiveMember("outboxpinrace1", "01081007001", "ci-outbox-pinrace-1", "Pass1234!");
        jdbcTemplate.update("UPDATE tb_mbr_m SET pin_fail_cnt = 4, pin_lck_dt = NULL WHERE sn = ?", member.getSn());
        String pinHash = memberRepository.findById(member.getSn()).orElseThrow().getPinHash();

        CyclicBarrier barrier = new CyclicBarrier(2);
        Instant now = Instant.now();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<PinVerificationOutcome> first = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return pinApprovalPersistenceService.recordVerificationOutcome(member.getSn(), pinHash, false, now);
            });
            Future<PinVerificationOutcome> second = executor.submit(() -> {
                barrier.await(5, TimeUnit.SECONDS);
                return pinApprovalPersistenceService.recordVerificationOutcome(member.getSn(), pinHash, false, now);
            });

            assertThat(first.get(10, TimeUnit.SECONDS).type()).isEqualTo(OutcomeType.LOCKED);
            assertThat(second.get(10, TimeUnit.SECONDS).type()).isEqualTo(OutcomeType.LOCKED);
        } finally {
            executor.shutdownNow();
        }

        Member locked = memberRepository.findById(member.getSn()).orElseThrow();
        assertThat(locked.getPinFailCnt()).isEqualTo(5);
        assertThat(locked.getPinLckDt()).isNotNull();
        assertThat(outboxEventRepository.count()).isEqualTo(1);
    }

    private Member saveActiveMember(String loginId, String phone, String ci, String rawPassword) {
        Member member = Member.builder()
            .rlnm("홍테스트")
            .brdt(LocalDate.of(1995, 3, 15))
            .telnoEnc(piiCryptoService.encryptPhone(phone))
            .telnoHash(piiCryptoService.hashPhone(phone))
            .ciHash(piiCryptoService.hashCi(ci))
            .sttsCd(MemberStatus.ACTIVE)
            .build();
        ReflectionTestUtils.setField(member, "pinHash", passwordEncoder.encode("258147"));
        member = memberRepository.save(member);
        memberCredentialRepository.save(MemberCredential.builder()
            .mbrSn(member.getSn())
            .certTypeCd(CredentialType.LOCAL)
            .lgnId(loginId)
            .pswdHash(passwordEncoder.encode(rawPassword))
            .build());
        return member;
    }

    private static String headerValue(ProducerRecord<String, String> record, String headerName) {
        var header = record.headers().lastHeader(headerName);
        assertThat(header).as("Kafka 헤더 %s", headerName).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
