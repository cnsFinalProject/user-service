package com.br.user.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.interfaces.RSAPrivateKey;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.mock.env.MockEnvironment;

class UserServiceConfigTest {

    private final UserServiceConfig config = new UserServiceConfig();
    private final DefaultResourceLoader resourceLoader = new DefaultResourceLoader();

    @Test
    void local_프로필에서는_키_경로가_없어도_임시_RSA_키를_생성한다() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.profiles.active", "local");
        env.setActiveProfiles("local");

        RSAPrivateKey key = config.jwtSigningPrivateKey("", resourceLoader, env);

        assertThat(key).isNotNull();
        assertThat(key.getAlgorithm()).isEqualTo("RSA");
    }

    @Test
    void 운영_프로필에서_키_경로가_비어있으면_기동에_실패한다() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("prod");

        assertThatThrownBy(() -> config.jwtSigningPrivateKey("", resourceLoader, env))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("JWT_PRIVATE_KEY_LOCATION");
    }
}
