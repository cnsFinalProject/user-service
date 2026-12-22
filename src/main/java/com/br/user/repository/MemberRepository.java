package com.br.user.repository;

import com.br.user.entity.Member;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface MemberRepository extends JpaRepository<Member, Long> {

    Optional<Member> findByCiHash(String ciHash);

    Optional<Member> findByTelnoHash(String telnoHash);

    /**
     * 7일 기한이 지난 PENDING 회원을 조건부로 EXPIRED로 전환하고 CI·휴대폰 해시 점유를 해제한다.
     * 동시 활성화(ACTIVE)와의 경쟁을 막기 위해 stts_cd = 'PENDING' AND crt_dt <= :cutoff 조건을 강제한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        update Member m
           set m.sttsCd = com.br.user.entity.MemberStatus.EXPIRED,
               m.ciHash = null,
               m.telnoHash = null,
               m.mdfcnDt = :now
         where m.sn = :sn
           and m.sttsCd = com.br.user.entity.MemberStatus.PENDING
           and m.crtDt <= :cutoff
        """)
    int expirePendingIfEligible(
        @Param("sn") Long sn,
        @Param("cutoff") Instant cutoff,
        @Param("now") Instant now
    );
}
