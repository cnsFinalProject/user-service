package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.br.user.dto.TokenPair;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("RS256 JWT 발급기 단위 테스트")
class JwtTokenIssuerTest {

    @Test
    void 가입_전용_토큰_발급_시_만료_시각과_JWT_클레임이_명세와_일치한다() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPrivateKey privateKey = (RSAPrivateKey) generator.generateKeyPair().getPrivate();

        Instant now = Instant.parse("2026-12-18T06:00:00Z");
        Duration ttl = Duration.ofMinutes(30);
        JwtTokenIssuer issuer = new JwtTokenIssuer(privateKey, Clock.fixed(now, ZoneOffset.UTC));

        TokenPair pair = issuer.issueSignupTokens("signup-123", ttl);

        Instant expectedExpiresAt = now.plus(ttl);
        assertThat(pair.accessTokenExpiresAt()).isEqualTo(expectedExpiresAt);
        assertThat(pair.refreshTokenExpiresAt()).isEqualTo(expectedExpiresAt);
        assertThat(pair.refreshToken()).isNotBlank();

        SignedJWT jwt = SignedJWT.parse(pair.accessToken());
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("baroborrow-user");
        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("signup-123");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("typ")).isEqualTo("SIGNUP");
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().toInstant()).isEqualTo(expectedExpiresAt);
    }

    @Test
    void ONBOARDING_토큰_발급_시_sub_typ_sid_클레임과_만료_시각이_게이트웨이_규격과_일치한다() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPrivateKey privateKey = (RSAPrivateKey) generator.generateKeyPair().getPrivate();

        Instant now = Instant.parse("2026-12-19T05:00:00Z");
        Instant accessExpiresAt = now.plus(Duration.ofMinutes(15));
        Instant refreshExpiresAt = now.plus(Duration.ofDays(7));
        JwtTokenIssuer issuer = new JwtTokenIssuer(privateKey, Clock.fixed(now, ZoneOffset.UTC));

        TokenPair pair = issuer.issueOnboardingTokens(
            42L,
            "sid-uuid-001",
            now,
            accessExpiresAt,
            refreshExpiresAt
        );

        assertThat(pair.accessTokenExpiresAt()).isEqualTo(accessExpiresAt);
        assertThat(pair.refreshTokenExpiresAt()).isEqualTo(refreshExpiresAt);
        assertThat(pair.refreshToken()).isNotBlank();

        SignedJWT jwt = SignedJWT.parse(pair.accessToken());
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("baroborrow-user");
        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("42");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("typ")).isEqualTo("ONBOARDING");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("sid")).isEqualTo("sid-uuid-001");
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().toInstant()).isEqualTo(accessExpiresAt);
    }
}
