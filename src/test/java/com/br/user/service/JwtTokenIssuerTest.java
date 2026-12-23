package com.br.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.br.common.error.BusinessException;
import com.br.common.error.CommonErrorCode;
import com.br.user.dto.TokenPair;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("RS256 JWT 발급기 단위 테스트")
class JwtTokenIssuerTest {

    private static final Instant NOW = Instant.parse("2026-12-23T01:00:00Z");
    private static RSAPrivateKey privateKey;
    private static JwtTokenIssuer issuer;

    @BeforeAll
    static void 키를_준비한다() throws Exception {
        privateKey = generatePrivateKey();
        issuer = new JwtTokenIssuer(privateKey, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 가입_전용_토큰_발급_시_만료_시각과_JWT_클레임이_명세와_일치한다() throws Exception {
        Instant now = Instant.parse("2026-12-18T06:00:00Z");
        Duration ttl = Duration.ofMinutes(30);
        JwtTokenIssuer issuer = new JwtTokenIssuer(privateKey, Clock.fixed(now, ZoneOffset.UTC));

        TokenPair pair = issuer.issueSignupTokens("signup-123", ttl);

        Instant expectedExpiresAt = now.plus(ttl);
        assertThat(pair.accessTokenExpiresAt()).isEqualTo(expectedExpiresAt);
        assertThat(pair.refreshTokenExpiresAt()).isEqualTo(expectedExpiresAt);
        assertThat(pair.refreshToken()).isNotBlank();
        assertThat(pair.refreshToken()).doesNotContain(".");
        assertUnauthenticated(pair.refreshToken());

        SignedJWT jwt = SignedJWT.parse(pair.accessToken());
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("baroborrow-user");
        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("signup-123");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("typ")).isEqualTo("SIGNUP");
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().toInstant()).isEqualTo(expectedExpiresAt);
    }

    @Test
    void ONBOARDING_토큰_발급_시_sub_typ_sid_클레임과_만료_시각이_게이트웨이_규격과_일치한다() throws Exception {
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
        assertThat(issuer.verifyRefreshToken(pair.refreshToken()))
            .isEqualTo(new JwtTokenIssuer.VerifiedRefreshToken(42L, "sid-uuid-001", "ONBOARDING", refreshExpiresAt));
    }

    @Test
    void 정식_회원_리프레시_토큰은_RS256으로_서명하고_발급마다_새_토큰_ID를_쓴다() throws Exception {
        Duration accessTtl = Duration.ofMinutes(15);
        Duration refreshTtl = Duration.ofDays(14);
        TokenPair tokens = issuer.issueUserTokens(42L, "sid", NOW, accessTtl, refreshTtl);
        TokenPair rotated = issuer.issueUserTokens(42L, "sid", NOW, accessTtl, refreshTtl);

        SignedJWT jwt = SignedJWT.parse(tokens.refreshToken());
        JWTClaimsSet claims = jwt.getJWTClaimsSet();
        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(claims.getIssuer()).isEqualTo(JwtTokenIssuer.ISSUER);
        assertThat(claims.getSubject()).isEqualTo("42");
        assertThat(claims.getStringClaim("sid")).isEqualTo("sid");
        assertThat(claims.getStringClaim("typ")).isEqualTo("REFRESH");
        assertThat(claims.getStringClaim("tokenScope")).isEqualTo("USER");
        assertThat(claims.getIssueTime().toInstant()).isEqualTo(NOW);
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plus(refreshTtl));
        assertThat(UUID.fromString(claims.getJWTID())).isNotEqualTo(
            UUID.fromString(SignedJWT.parse(rotated.refreshToken()).getJWTClaimsSet().getJWTID())
        );
        assertThat(issuer.verifyRefreshToken(tokens.refreshToken()))
            .isEqualTo(new JwtTokenIssuer.VerifiedRefreshToken(42L, "sid", "USER", NOW.plus(refreshTtl)));
        assertUnauthenticated(tokens.accessToken());
    }

    @ParameterizedTest
    @ValueSource(strings = {"iss", "typ", "sub", "sid", "tokenScope", "jti", "exp"})
    void 필수_클레임이_누락되면_서명이_유효해도_거절한다(String claim) throws Exception {
        var claims = validClaims().claim(claim, null).build();
        assertUnauthenticated(sign(JWSAlgorithm.RS256, claims, privateKey));
    }

    @Test
    void 잘못된_발급자_범위_회원_번호_세션_및_토큰_ID는_거절한다() throws Exception {
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().issuer("other").build(), privateKey));
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().claim("tokenScope", "SIGNUP").build(), privateKey));
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().subject("0").build(), privateKey));
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().subject("9223372036854775808").build(), privateKey));
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().claim("sid", " ").build(), privateKey));
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().jwtID(" ").build(), privateKey));
    }

    @Test
    void 만료_시각_도달_또는_다른_키나_알고리즘으로_서명한_토큰은_거절한다() throws Exception {
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().expirationTime(Date.from(NOW)).build(), privateKey));
        assertUnauthenticated(sign(JWSAlgorithm.RS256, validClaims().build(), generatePrivateKey()));
        assertUnauthenticated(sign(JWSAlgorithm.RS512, validClaims().build(), privateKey));
        assertUnauthenticated("잘못된 형식");
    }

    @Test
    void 공개_지수가_없는_개인키를_설정하면_생성에_실패한다() {
        assertThatThrownBy(() -> new JwtTokenIssuer(mock(RSAPrivateKey.class), Clock.fixed(NOW, ZoneOffset.UTC)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("RSAPrivateCrtKey");
    }

    private static JWTClaimsSet.Builder validClaims() {
        return new JWTClaimsSet.Builder()
            .issuer(JwtTokenIssuer.ISSUER)
            .subject("42")
            .claim("typ", "REFRESH")
            .claim("sid", "sid")
            .claim("tokenScope", "USER")
            .jwtID("jti")
            .expirationTime(Date.from(NOW.plusSeconds(60)));
    }

    private static String sign(JWSAlgorithm algorithm, JWTClaimsSet claims, RSAPrivateKey key) throws Exception {
        var jwt = new SignedJWT(new JWSHeader(algorithm), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static RSAPrivateKey generatePrivateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return (RSAPrivateKey) generator.generateKeyPair().getPrivate();
    }

    private static void assertUnauthenticated(String token) {
        assertThatExceptionOfType(BusinessException.class)
            .isThrownBy(() -> issuer.verifyRefreshToken(token))
            .satisfies(error -> assertThat(error.getErrorCode()).isEqualTo(CommonErrorCode.UNAUTHENTICATED));
    }
}
