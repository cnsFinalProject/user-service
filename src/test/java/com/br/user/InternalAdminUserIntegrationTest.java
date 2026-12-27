package com.br.user;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.br.common.web.ServiceTokenInterceptor;
import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberBankAccount;
import com.br.user.entity.MemberBankAccountStatus;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberBankAccountRepository;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import com.br.user.service.PiiCryptoService;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "SERVICE_TOKEN=" + InternalAdminUserIntegrationTest.TEST_SERVICE_TOKEN)
@AutoConfigureMockMvc
@DisplayName("WBS 3.2.6.4 INT-USR-06·07 실제 MariaDB 및 ServiceTokenInterceptor 통합 검증")
class InternalAdminUserIntegrationTest {

    static final String TEST_SERVICE_TOKEN = "admin-internal-test-token";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MemberRepository memberRepository;

    @Autowired
    private MemberCredentialRepository memberCredentialRepository;

    @Autowired
    private MemberBankAccountRepository memberBankAccountRepository;

    @Autowired
    private PiiCryptoService piiCryptoService;

    @Test
    void 서비스_토큰이_없거나_틀리면_INT_USR_06과_07_모두_401로_차단한다() throws Exception {
        mockMvc.perform(get("/internal/admin/users").param("q", "1"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mockMvc.perform(get("/internal/admin/users/stats")
                .header(ServiceTokenInterceptor.HEADER, "wrong-token"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void INT_USR_06_실제_DB_기반_회원번호_대소문자_아이디_검색과_상세조회를_검증한다() throws Exception {
        Member active = saveMember("홍길동", "01081001001", "ci-adm-1", MemberStatus.ACTIVE, Instant.now());
        ReflectionTestUtils.setField(active, "pinLckDt", Instant.now());
        memberRepository.save(active);

        memberCredentialRepository.save(MemberCredential.builder()
            .mbrSn(active.getSn())
            .certTypeCd(CredentialType.LOCAL)
            .lgnId("AdminTarget1")
            .pswdHash("$2a$10$dummyhash")
            .build());
        memberBankAccountRepository.save(MemberBankAccount.builder()
            .mbrSn(active.getSn())
            .bankCd("901")
            .bacntNoEnc(piiCryptoService.encryptAccountNumber("9011234567123"))
            .bacntNoHash(piiCryptoService.hashAccountNumber("9011234567123"))
            .dpstrNm("홍길동")
            .fntcUtztnNo("199081000000000000000001")
            .rprsYn(true)
            .sttsCd(MemberBankAccountStatus.ACTIVE)
            .build());

        // 대소문자 다른 로그인 아이디 정확 검색
        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("q", "admintarget1"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.items.length()").value(1))
            .andExpect(jsonPath("$.items[0].userId").value(active.getSn()))
            .andExpect(jsonPath("$.items[0].loginIdMasked").value("Ad**********"))
            .andExpect(jsonPath("$.items[0].nameMasked").value("홍*동"))
            .andExpect(jsonPath("$.items[0].phoneMasked").value("010-****-1001"))
            .andExpect(jsonPath("$.items[0].identityVerified").value(true))
            .andExpect(jsonPath("$.items[0].primaryAccountSet").value(true));

        // 회원번호 상세 조회 (pinLocked=true 확인)
        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", String.valueOf(active.getSn())))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.member.userId").value(active.getSn()))
            .andExpect(jsonPath("$.member.pinLocked").value(true))
            .andExpect(jsonPath("$.member.signupStep").doesNotExist())
            .andExpect(jsonPath("$.member.pendingExpiresAt").doesNotExist());

        // 7일 경과 PENDING 회원 상세 조회 → EXPIRED 판정
        Member expiredPending = saveMember(
            "홍만료", "01081001002", "ci-adm-2", MemberStatus.PENDING, Instant.now().minus(Duration.ofDays(8))
        );
        mockMvc.perform(get("/internal/admin/users")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN)
                .param("userId", String.valueOf(expiredPending.getSn())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.member.status").value("EXPIRED"))
            .andExpect(jsonPath("$.member.nameMasked").doesNotExist())
            .andExpect(jsonPath("$.member.signupStep").doesNotExist());
    }

    @Test
    void INT_USR_07_통계는_ACTIVE와_SUSPENDED만_집계하고_PENDING_EXPIRED_WITHDRAWN은_제외한다() throws Exception {
        long baseline = memberRepository.countBySttsCdIn(java.util.List.of(MemberStatus.ACTIVE, MemberStatus.SUSPENDED));

        saveMember("김활성", "01082001001", "ci-stat-1", MemberStatus.ACTIVE, Instant.now());
        saveMember("이정지", "01082001002", "ci-stat-2", MemberStatus.SUSPENDED, Instant.now());
        saveMember("박대기", "01082001003", "ci-stat-3", MemberStatus.PENDING, Instant.now());

        Member withdrawn = Member.builder()
            .rlnm("최탈퇴")
            .brdt(LocalDate.of(1995, 1, 1))
            .telnoEnc(piiCryptoService.encryptPhone("01082001004"))
            .telnoHash(piiCryptoService.hashPhone("01082001004"))
            .ciHash(piiCryptoService.hashCi("ci-stat-4"))
            .sttsCd(MemberStatus.WITHDRAWN)
            .build();
        ReflectionTestUtils.setField(withdrawn, "whdwlDt", Instant.now());
        memberRepository.save(withdrawn);

        memberRepository.save(Member.builder()
            .sttsCd(MemberStatus.EXPIRED)
            .build());

        mockMvc.perform(get("/internal/admin/users/stats")
                .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
            .andExpect(jsonPath("$.members").value(baseline + 2));
    }

    private Member saveMember(String name, String phone, String ci, MemberStatus status, Instant crtDt) {
        return memberRepository.save(Member.builder()
            .rlnm(name)
            .brdt(LocalDate.of(1998, 6, 15))
            .telnoEnc(piiCryptoService.encryptPhone(phone))
            .telnoHash(piiCryptoService.hashPhone(phone))
            .ciHash(piiCryptoService.hashCi(ci))
            .sttsCd(status)
            .crtDt(crtDt)
            .build());
    }
}
