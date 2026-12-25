package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.error.BusinessException;
import com.br.common.web.ServiceTokenInterceptor;
import com.br.user.dto.PinApprovalPurpose;
import com.br.user.dto.PinApprovalRequest;
import com.br.user.entity.Member;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.IdentityVerificationRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.repository.PinApprovalTokenRepository;
import com.br.user.service.PinApprovalService;
import com.br.user.service.SignerIdentityCheckPersistenceService;
import com.br.user.service.UserErrorCode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "SERVICE_TOKEN=" + PinApprovalAndSignerIntegrationTest.TEST_SERVICE_TOKEN)
@AutoConfigureMockMvc
@DisplayName("API-USR-09 · INT-USR-03 · INT-USR-04 실제 MariaDB 및 ServiceTokenInterceptor 통합 검증")
class PinApprovalAndSignerIntegrationTest {

    static final String TEST_SERVICE_TOKEN = "integration-test-pin-service-token";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private IdentityVerificationRepository identityVerificationRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private PinApprovalService pinApprovalService;

    @Autowired
    private SignerIdentityCheckPersistenceService signerPersistenceService;

    @MockitoBean
    private PinApprovalTokenRepository pinApprovalTokenRepository;

    @Test
    void 실제_컨텍스트에서_내부_승인소비와_서명확인_경로는_서비스_토큰_없이_401로_차단된다() throws Exception {
        mockMvc.perform(post("/internal/approvals/consume")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"approvalToken":"pat_x","userId":1,"purpose":"DISBURSE","targetId":1,"operationId":"op-1"}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mockMvc.perform(post("/internal/identity-verifications/check")
                .header(ServiceTokenInterceptor.HEADER, "wrong-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"identityVerificationId":"iv_1","userId":1}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void 실제_MariaDB에서_PIN_4회_실패는_롤백되지_않고_커밋되며_5회째_잠긴다() {
        when(pinApprovalTokenRepository.currentGeneration(anyLong())).thenReturn("0");
        Instant now = Instant.now();
        Long memberSn = null;
        try {
            Member member = Member.builder()
                .rlnm("김핀테")
                .brdt(LocalDate.of(1994, 4, 4))
                .telnoEnc(new byte[] {1, 2, 3, 4})
                .telnoHash("d".repeat(64))
                .ciHash("e".repeat(64))
                .sttsCd(MemberStatus.ACTIVE)
                .crtDt(now)
                .mdfcnDt(now)
                .build();
            ReflectionTestUtils.setField(member, "pinHash", passwordEncoder.encode("258147"));
            member = memberRepository.saveAndFlush(member);
            memberSn = member.getSn();

            PinApprovalRequest wrongPin = new PinApprovalRequest("000000", PinApprovalPurpose.DISBURSE, 10L);
            final Long targetMemberSn = memberSn;

            for (int attempt = 1; attempt <= 4; attempt++) {
                int expectedRemaining = 5 - attempt;
                assertThatThrownBy(() -> pinApprovalService.issueApprovalToken(targetMemberSn, wrongPin))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> {
                        BusinessException be = (BusinessException) ex;
                        assertThat(be.getErrorCode()).isEqualTo(UserErrorCode.PIN_MISMATCH);
                        assertThat(be.getDetails()).containsEntry("remainingAttempts", expectedRemaining);
                    });
                assertThat(memberRepository.findById(memberSn).orElseThrow().getPinFailCnt()).isEqualTo(attempt);
            }

            // 5회째 실패 → 423 PIN_LOCKED + pinLckDt 커밋
            assertThatThrownBy(() -> pinApprovalService.issueApprovalToken(targetMemberSn, wrongPin))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(UserErrorCode.PIN_LOCKED);

            Member locked = memberRepository.findById(memberSn).orElseThrow();
            assertThat(locked.getPinFailCnt()).isEqualTo(5);
            assertThat(locked.getPinLckDt()).isNotNull();
        } finally {
            if (memberSn != null) {
                memberRepository.deleteById(memberSn);
            }
        }
    }

    @Test
    void 실제_MariaDB에서_서명_본인인증_이력은_동일_회원_재시도를_허용하고_타회원_재사용은_차단한다() throws Exception {
        Instant now = Instant.now();
        String ci1 = "1".repeat(64);
        String ci2 = "2".repeat(64);
        String verId = "iv_sign_it_" + System.nanoTime();
        Long member1Sn = null;
        Long member2Sn = null;

        try {
            Member m1 = memberRepository.saveAndFlush(Member.builder()
                .rlnm("서명자일")
                .brdt(LocalDate.of(1991, 1, 1))
                .telnoEnc(new byte[] {1, 2, 3, 4})
                .telnoHash("f".repeat(64))
                .ciHash(ci1)
                .sttsCd(MemberStatus.ACTIVE)
                .crtDt(now)
                .mdfcnDt(now)
                .build());
            member1Sn = m1.getSn();

            Member m2 = memberRepository.saveAndFlush(Member.builder()
                .rlnm("서명자이")
                .brdt(LocalDate.of(1992, 2, 2))
                .telnoEnc(new byte[] {1, 2, 3, 4})
                .telnoHash("9".repeat(64))
                .ciHash(ci2)
                .sttsCd(MemberStatus.ACTIVE)
                .crtDt(now)
                .mdfcnDt(now)
                .build());
            member2Sn = m2.getSn();

            // 최초 저장 및 동일 회원 동시 2건 재시도(REPEATABLE READ Current Read) 모두 true
            String concurrentVerId = "iv_sign_concurrent_" + System.nanoTime();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                CyclicBarrier barrier = new CyclicBarrier(2);
                final long targetUser1 = member1Sn;
                Callable<Boolean> task = () -> {
                    barrier.await();
                    return signerPersistenceService.recordOrVerifySignHistory(
                        targetUser1, ci1, concurrentVerId, now, now
                    );
                };
                Future<Boolean> f1 = pool.submit(task);
                Future<Boolean> f2 = pool.submit(task);
                assertThat(f1.get()).isTrue();
                assertThat(f2.get()).isTrue();
            } finally {
                pool.shutdownNow();
                identityVerificationRepository.findByOffrCdAndOffrDlngId("PORTONE", concurrentVerId)
                    .ifPresent(iv -> identityVerificationRepository.deleteById(iv.getSn()));
            }

            // 최초 저장 성공
            assertThat(signerPersistenceService.recordOrVerifySignHistory(member1Sn, ci1, verId, now, now)).isTrue();
            // 동일 회원·SIGN 재시도 허용
            assertThat(signerPersistenceService.recordOrVerifySignHistory(member1Sn, ci1, verId, now, now)).isTrue();
            // 타 회원 재사용 차단
            assertThat(signerPersistenceService.recordOrVerifySignHistory(member2Sn, ci2, verId, now, now)).isFalse();

            // 실제 SERVICE_TOKEN으로 내부 경로 200 OK 통과 확인 (존재하지 않는 회원은 match=false)
            mockMvc.perform(post("/internal/identity-verifications/check")
                    .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""
                        {"identityVerificationId":"iv_not_used","userId":999999999}
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.match").value(false));
        } finally {
            identityVerificationRepository.findByOffrCdAndOffrDlngId("PORTONE", verId)
                .ifPresent(iv -> identityVerificationRepository.deleteById(iv.getSn()));
            if (member1Sn != null) {
                memberRepository.deleteById(member1Sn);
            }
            if (member2Sn != null) {
                memberRepository.deleteById(member2Sn);
            }
        }
    }
}
