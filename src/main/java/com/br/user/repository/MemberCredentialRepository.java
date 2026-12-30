package com.br.user.repository;

import com.br.user.entity.CredentialType;
import com.br.user.entity.MemberCredential;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberCredentialRepository extends JpaRepository<MemberCredential, Long> {

    Optional<MemberCredential> findByLgnId(String lgnId);

    Optional<MemberCredential> findByCertTypeCdAndLgnId(CredentialType certTypeCd, String lgnId);

    Optional<MemberCredential> findByCertTypeCdAndOffrMbrNo(CredentialType certTypeCd, String offrMbrNo);

    Optional<MemberCredential> findByMbrSnAndCertTypeCd(Long mbrSn, CredentialType certTypeCd);

    boolean existsByMbrSnAndCertTypeCd(Long mbrSn, CredentialType certTypeCd);

    /**
     * 회원 일련번호 기준 인증수단을 일괄 삭제한다.
     * 파생 삭제(SELECT 후 remove) 대신 벌크 DELETE를 사용해 동시 만료 경합 시 이미 삭제된 행에서도 멱등하게 동작한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from MemberCredential c where c.mbrSn = :mbrSn")
    void deleteByMbrSn(@Param("mbrSn") Long mbrSn);

    /**
     * 로그인 성공 시 해당 인증 수단 행의 최종 로그인 시각(last_lgn_dt)과 수정 시각을 갱신한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update MemberCredential c
           set c.lastLgnDt = :now,
               c.mdfcnDt = :now
         where c.sn = :sn
        """)
    int updateLastLoginAt(@Param("sn") Long sn, @Param("now") Instant now);

    /**
     * 비밀번호 재설정·변경 시 현재 비밀번호 해시가 일치할 때만 조건부로 새 비밀번호 해시를 반영한다.
     * 동시 비밀번호 변경 요청이 서로 덮어쓰는 경합을 차단한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update MemberCredential c
           set c.pswdHash = :newPasswordHash,
               c.mdfcnDt = :now
         where c.sn = :sn
           and c.certTypeCd = com.br.user.entity.CredentialType.LOCAL
           and c.pswdHash = :expectedCurrentHash
        """)
    int updatePasswordHashIfMatches(
        @Param("sn") Long sn,
        @Param("expectedCurrentHash") String expectedCurrentHash,
        @Param("newPasswordHash") String newPasswordHash,
        @Param("now") Instant now
    );
}
