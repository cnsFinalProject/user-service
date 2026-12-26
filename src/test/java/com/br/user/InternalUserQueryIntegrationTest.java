package com.br.user;

import static org.assertj.core.api.Assertions.assertThat;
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
import com.br.user.service.InternalUserQueryService;
import com.br.user.service.PiiCryptoService;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "SERVICE_TOKEN=" + InternalUserQueryIntegrationTest.TEST_SERVICE_TOKEN)
@AutoConfigureMockMvc
@DisplayName("INT-USR-01·02 실제 MariaDB 조회 및 ServiceTokenInterceptor 통합 검증")
class InternalUserQueryIntegrationTest {

    static final String TEST_SERVICE_TOKEN = "integration-test-service-token";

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

    @Autowired
    private InternalUserQueryService internalUserQueryService;

    @Test
    void 실제_애플리케이션_컨텍스트에서_서비스_토큰이_없거나_틀리면_두_내부_경로_모두_401로_차단한다() throws Exception {
        mockMvc.perform(get("/internal/users/{userId}/summary", 1L))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mockMvc.perform(get("/internal/users/by-login-id/{loginId}", "baro_any")
                .header(ServiceTokenInterceptor.HEADER, "invalid-service-token"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        mockMvc.perform(get("/internal/users/{userId}/transfer-account", 1L))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void 실제_MariaDB에서_당사자_요약과_아이디_기반_초대_대상_조회와_대표계좌_조건이_정상_동작한다() throws Exception {
        Instant joinedAt = Instant.now().minusSeconds(3600);
        String phone = "01012340099";

        Long memberSn = null;
        Long credentialSn = null;
        Long nonPrimaryAccountSn = null;
        Long primaryAccountSn = null;
        try {
            Member member = Member.builder()
                .rlnm("홍길동")
                .brdt(LocalDate.of(1995, 5, 10))
                .telnoEnc(piiCryptoService.encryptPhone(phone))
                .telnoHash(piiCryptoService.hashPhone(phone))
                .ciHash("c".repeat(64))
                .sttsCd(MemberStatus.ACTIVE)
                .crtDt(joinedAt)
                .mdfcnDt(joinedAt)
                .build();
            ReflectionTestUtils.setField(member, "pinHash", "$2a$10$pinHashForIntegrationTest0000000000000000000000000000");
            member = memberRepository.saveAndFlush(member);
            memberSn = member.getSn();

            MemberCredential cred = memberCredentialRepository.saveAndFlush(MemberCredential.builder()
                .mbrSn(memberSn)
                .certTypeCd(CredentialType.LOCAL)
                .lgnId("baro_internal_it")
                .pswdHash("$2a$10$passwordHashForIntegrationTest00000000000000000000000")
                .crtDt(joinedAt)
                .mdfcnDt(joinedAt)
                .build());
            credentialSn = cred.getSn();

            // 비대표 활성 계좌만 있을 때는 primaryAccountSet == false
            MemberBankAccount nonPrimary = memberBankAccountRepository.saveAndFlush(MemberBankAccount.builder()
                .mbrSn(memberSn)
                .bankCd("088")
                .bacntNoEnc(piiCryptoService.encryptAccountNumber("110111111111"))
                .bacntNoHash(piiCryptoService.hashAccountNumber("110111111111"))
                .dpstrNm("홍길동")
                .idntyDt(joinedAt)
                .fntcUtztnNo("123456789012345678901231")
                .rprsYn(false)
                .sttsCd(MemberBankAccountStatus.ACTIVE)
                .crtDt(joinedAt)
                .mdfcnDt(joinedAt)
                .build());
            nonPrimaryAccountSn = nonPrimary.getSn();

            assertThat(internalUserQueryService.getUserSummary(memberSn).primaryAccountSet()).isFalse();
            mockMvc.perform(get("/internal/users/{userId}/transfer-account", memberSn)
                    .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));

            // 대표 활성 계좌 등록 후 primaryAccountSet == true
            MemberBankAccount primary = memberBankAccountRepository.saveAndFlush(MemberBankAccount.builder()
                .mbrSn(memberSn)
                .bankCd("088")
                .bacntNoEnc(piiCryptoService.encryptAccountNumber("110123456789"))
                .bacntNoHash(piiCryptoService.hashAccountNumber("110123456789"))
                .dpstrNm("홍길동")
                .idntyDt(joinedAt)
                .fntcUtztnNo("123456789012345678901234")
                .rprsYn(true)
                .sttsCd(MemberBankAccountStatus.ACTIVE)
                .crtDt(joinedAt)
                .mdfcnDt(joinedAt)
                .build());
            primaryAccountSn = primary.getSn();

            var summary = internalUserQueryService.getUserSummary(memberSn);
            assertThat(summary.name()).isEqualTo("홍길동");
            assertThat(summary.birthDate()).isEqualTo(LocalDate.of(1995, 5, 10));
            assertThat(summary.phoneMasked()).isEqualTo("010-****-0099");
            assertThat(summary.loginId()).isEqualTo("baro_internal_it");
            assertThat(summary.status()).isEqualTo(MemberStatus.ACTIVE);
            assertThat(summary.primaryAccountSet()).isTrue();
            assertThat(summary.pinSet()).isTrue();

            var lookup = internalUserQueryService.findUserByLoginId("baro_internal_it");
            assertThat(lookup.userId()).isEqualTo(memberSn);
            assertThat(lookup.nameMasked()).isEqualTo("홍*동");
            assertThat(lookup.phoneLast4()).isEqualTo("0099");
            assertThat(lookup.status()).isEqualTo(MemberStatus.ACTIVE);

            mockMvc.perform(get("/internal/users/{userId}/summary", memberSn)
                    .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("홍길동"))
                .andExpect(jsonPath("$.primaryAccountSet").value(true));

            mockMvc.perform(get("/internal/users/by-login-id/{loginId}", "baro_internal_it")
                    .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(memberSn))
                .andExpect(jsonPath("$.nameMasked").value("홍*동"))
                .andExpect(jsonPath("$.phoneLast4").value("0099"));

            mockMvc.perform(get("/internal/users/{userId}/transfer-account", memberSn)
                    .header(ServiceTokenInterceptor.HEADER, TEST_SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.fintechUseNum").value("123456789012345678901234"))
                .andExpect(jsonPath("$.bankCode").value("088"))
                .andExpect(jsonPath("$.holderName").value("홍길동"));
        } finally {
            if (primaryAccountSn != null) {
                memberBankAccountRepository.deleteById(primaryAccountSn);
            }
            if (nonPrimaryAccountSn != null) {
                memberBankAccountRepository.deleteById(nonPrimaryAccountSn);
            }
            if (credentialSn != null) {
                memberCredentialRepository.deleteById(credentialSn);
            }
            if (memberSn != null) {
                memberRepository.deleteById(memberSn);
            }
        }
    }
}
