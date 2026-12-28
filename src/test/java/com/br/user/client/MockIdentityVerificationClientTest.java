package com.br.user.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class MockIdentityVerificationClientTest {

    private final MockIdentityVerificationClient client = new MockIdentityVerificationClient(new MockEnvironment());

    @Test
    void 가입용으로_발급한_ID는_ID마다_다른_사람이고_다시_불러도_같은_사람이다() {
        VerifiedIdentity one = client.verify("iv_" + "a".repeat(32));
        VerifiedIdentity again = client.verify("iv_" + "a".repeat(32));
        VerifiedIdentity other = client.verify("iv_" + "b".repeat(32));

        assertThat(one.name()).isEqualTo("홍길동");
        assertThat(one.phoneNumber()).matches("0100\\d{7}").isEqualTo(again.phoneNumber());
        assertThat(one.ci()).isEqualTo(again.ci()).isNotEqualTo(other.ci());
    }

    @Test
    void 발급한_ID가_많아도_번호가_겹치지_않고_시드_번호도_나오지_않는다() {
        Set<String> phones = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String id = "iv_" + UUID.nameUUIDFromBytes(("signup" + i).getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
            phones.add(client.verify(id).phoneNumber());
        }

        assertThat(phones).hasSize(1000).noneMatch(phone -> phone.startsWith("010000000"));
    }

    @Test
    void 모르는_ID는_거절한다() {
        for (String id : new String[] {null, "", "seed-00-x", "seed-09-x", "seed-01", "iv_test"}) {
            assertThatThrownBy(() -> client.verify(id)).isInstanceOf(IdentityVerificationRejectedException.class);
        }
    }
}
