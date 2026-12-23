package com.br.user.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;

@ExtendWith(MockitoExtension.class)
@DisplayName("Valkey 로그인 실패 제한 저장소 단위 테스트")
class LoginFailureRepositoryTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    private LoginFailureRepository repository;

    @BeforeEach
    void setUp() {
        repository = new LoginFailureRepository(stringRedisTemplate);
    }

    @Test
    void 시도_선점_Lua는_임계치_미만이면_증가된_횟수를_반환하고_초과면_음수1을_반환한다() {
        Duration ttl = Duration.ofMinutes(15);
        when(stringRedisTemplate.execute(
            eq(LoginFailureRepository.RESERVE_ATTEMPT_SCRIPT),
            eq(List.of("login:fail:hmac-1")),
            eq("5"),
            eq(String.valueOf(ttl.toMillis()))
        )).thenReturn(1L, 5L, -1L);

        assertThat(repository.reserveAttempt("hmac-1", 5L, ttl)).isEqualTo(1L);
        assertThat(repository.reserveAttempt("hmac-1", 5L, ttl)).isEqualTo(5L);
        assertThat(repository.reserveAttempt("hmac-1", 5L, ttl)).isEqualTo(-1L);
    }

    @Test
    void 로그인_성공_시_실패_카운터_키를_삭제한다() {
        repository.clearFailures("hmac-1");

        verify(stringRedisTemplate).delete("login:fail:hmac-1");
    }
}
