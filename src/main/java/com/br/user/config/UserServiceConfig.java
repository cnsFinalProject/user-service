package com.br.user.config;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.util.Base64;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * user-service 전용 설정(UTC 시각, BCrypt 해시, RS256 JWT 서명용 개인키).
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(KakaoProperties.class)
public class UserServiceConfig {

    @Bean
    public Clock utcClock() {
        return Clock.systemUTC();
    }

    /** 비밀번호·PIN 단방향 해시용 BCrypt 인코더 (DB-06). */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * RS256 JWT 서명용 개인키.
     * dev/prod 환경은 JWT_PRIVATE_KEY_LOCATION(PKCS#8 PEM) 주입이 필수이며 미설정 시 즉시 기동을 중단(Fail-Fast)한다.
     * local/test 프로필에서만 미지정 시 임시 2048비트 키를 생성해 단독 실행·테스트를 지원한다.
     */
    @Bean
    public RSAPrivateKey jwtSigningPrivateKey(
        @Value("${JWT_PRIVATE_KEY_LOCATION:}") String privateKeyLocation,
        ResourceLoader resourceLoader,
        Environment environment
    ) {
        if (privateKeyLocation == null || privateKeyLocation.isBlank()) {
            if (!environment.acceptsProfiles(Profiles.of("local", "test"))) {
                throw new IllegalStateException(
                    "JWT_PRIVATE_KEY_LOCATION이 설정되지 않았습니다. local/test 외 환경에서는 RS256 개인키 경로가 필수입니다."
                );
            }
            log.warn("JWT_PRIVATE_KEY_LOCATION이 비어 있어 local/test용 임시 RSA 키를 생성합니다. gateway 연동 시 키 쌍을 맞춰야 합니다.");
            return generateEphemeralRsaPrivateKey();
        }
        try {
            Resource resource = resourceLoader.getResource(privateKeyLocation);
            String pem = new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String base64 = pem
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s", "");
            byte[] decoded = Base64.getDecoder().decode(base64);
            return (RSAPrivateKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(decoded));
        } catch (Exception e) {
            throw new IllegalStateException("JWT 개인키를 불러오지 못했습니다: " + privateKeyLocation, e);
        }
    }

    private static RSAPrivateKey generateEphemeralRsaPrivateKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return (RSAPrivateKey) generator.generateKeyPair().getPrivate();
        } catch (Exception e) {
            throw new IllegalStateException("임시 RSA 키 생성에 실패했습니다.", e);
        }
    }
}
