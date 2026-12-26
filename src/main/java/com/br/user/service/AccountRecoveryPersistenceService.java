package com.br.user.service;

import com.br.user.entity.CredentialType;
import com.br.user.entity.Member;
import com.br.user.entity.MemberCredential;
import com.br.user.entity.MemberStatus;
import com.br.user.repository.MemberCredentialRepository;
import com.br.user.repository.MemberRepository;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 아이디 찾기(API-USR-17) · 비밀번호 재설정(API-USR-18) 전용 DB 트랜잭션 서비스 (WBS 3.2.4).
 *
 * <p>Valkey 토큰 소비·세션 강제 종료·BCrypt 해싱은 트랜잭션 밖({@link AccountRecoveryService})에서 수행하고,
 * 이 서비스는 회원·자격증명 조회와 조건부 비밀번호 해시 업데이트 트랜잭션만 짧게 담당한다.
 */
@Service
@RequiredArgsConstructor
public class AccountRecoveryPersistenceService {

    private final MemberRepository memberRepository;
    private final MemberCredentialRepository memberCredentialRepository;

    /**
     * 확인 토큰의 회원번호(선택)와 CI 해시를 기준으로 ACTIVE 회원 및 LOCAL 자격증명을 조회한다.
     * 토큰에 회원번호가 이미 바인딩되어 있으면 다른 회원으로 재매핑하지 않고 해당 회원의 ACTIVE 상태와 CI 일치만 검증한다.
     */
    @Transactional(readOnly = true)
    public Optional<ActiveLocalAccount> findActiveLocalAccount(Long memberSn, String ciHash) {
        if (ciHash == null || ciHash.isBlank()) {
            return Optional.empty();
        }
        Optional<Member> memberOpt = memberSn != null
            ? memberRepository.findById(memberSn)
                .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE)
                .filter(member -> ciHash.equals(member.getCiHash()))
            : memberRepository.findByCiHash(ciHash)
                .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE);

        return memberOpt.flatMap(member ->
            memberCredentialRepository.findByMbrSnAndCertTypeCd(member.getSn(), CredentialType.LOCAL)
                .filter(cred -> cred.getLgnId() != null && !cred.getLgnId().isBlank())
                .filter(cred -> cred.getPswdHash() != null && !cred.getPswdHash().isBlank())
                .map(cred -> new ActiveLocalAccount(
                    member.getSn(),
                    cred.getSn(),
                    cred.getLgnId(),
                    cred.getPswdHash(),
                    member.getCrtDt()
                ))
        );
    }

    /**
     * 로그인된 회원(API-USR-21 비밀번호 변경)의 ACTIVE 상태 및 LOCAL 자격증명을 회원번호로 조회한다.
     */
    @Transactional(readOnly = true)
    public Optional<ActiveLocalAccount> findActiveLocalAccountByMemberSn(long memberSn) {
        return memberRepository.findById(memberSn)
            .filter(member -> member.getSttsCd() == MemberStatus.ACTIVE)
            .flatMap(member ->
                memberCredentialRepository.findByMbrSnAndCertTypeCd(member.getSn(), CredentialType.LOCAL)
                    .filter(cred -> cred.getLgnId() != null && !cred.getLgnId().isBlank())
                    .filter(cred -> cred.getPswdHash() != null && !cred.getPswdHash().isBlank())
                    .map(cred -> new ActiveLocalAccount(
                        member.getSn(),
                        cred.getSn(),
                        cred.getLgnId(),
                        cred.getPswdHash(),
                        member.getCrtDt()
                    ))
            );
    }

    /**
     * 현재 비밀번호 해시가 예상값과 일치할 때만 조건부로 새 비밀번호 해시를 반영한다.
     *
     * @return 1건 반영 성공 시 {@code true}, 동시 변경으로 불일치 시 {@code false}
     */
    @Transactional
    public boolean updatePasswordHashIfMatches(
        Long credentialSn,
        String expectedCurrentHash,
        String newPasswordHash,
        Instant now
    ) {
        int updated = memberCredentialRepository.updatePasswordHashIfMatches(
            credentialSn,
            expectedCurrentHash,
            newPasswordHash,
            now
        );
        return updated == 1;
    }

    public record ActiveLocalAccount(
        Long memberSn,
        Long credentialSn,
        String loginId,
        String passwordHash,
        Instant createdAt
    ) {
        @Override
        public String toString() {
            return "ActiveLocalAccount[memberSn=" + memberSn
                + ", credentialSn=" + credentialSn
                + ", createdAt=" + createdAt + "]";
        }
    }
}
