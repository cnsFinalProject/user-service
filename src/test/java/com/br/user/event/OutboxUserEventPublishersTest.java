package com.br.user.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.br.common.event.EventPublisher;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

class OutboxUserEventPublishersTest {

    private final EventPublisher publisher = mock(EventPublisher.class);
    private final OutboxUserLoggedOutEventPublisher logout = new OutboxUserLoggedOutEventPublisher(publisher);
    private final OutboxSessionReplacedEventPublisher replace = new OutboxSessionReplacedEventPublisher(publisher);
    private final OutboxUserWithdrawnEventPublisher withdraw = new OutboxUserWithdrawnEventPublisher(publisher);
    private final OutboxPinLockedEventPublisher pinLocked = new OutboxPinLockedEventPublisher(publisher);

    @Test
    void PIN_잠금은_회원번호만_보내며_기존_트랜잭션이_필수다() throws NoSuchMethodException {
        pinLocked.publishPinLocked(42L, Instant.EPOCH);
        var event = new PinLockedEvent(42L);
        verify(publisher).publish("pin-locked", "42", event);
        assertThat(new JsonMapper().writeValueAsString(event)).isEqualTo("{\"userId\":42}");
        Transactional tx = OutboxPinLockedEventPublisher.class
            .getMethod("publishPinLocked", Long.class, Instant.class).getAnnotation(Transactional.class);
        assertThat(tx.propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @Test
    void 로그아웃은_회원번호를_키로_기기와_세션만_함께_보낸다() {
        logout.publishUserLoggedOut(42L, "sid", " device ", Instant.EPOCH);
        verify(publisher).publish("user-logged-out", "42", new UserLoggedOutEvent(42L, "device", "sid"));
    }

    @Test
    void 세션_교체는_이전_세션과_양쪽_기기만_회원번호와_함께_보낸다() {
        replace.publishSessionReplaced(42L, "old", "new", " a ", " b ", Instant.EPOCH);
        verify(publisher).publish("session-replaced", "42", new SessionReplacedEvent(42L, "a", "old", "b"));
    }

    @Test
    void 탈퇴는_회원번호만_보내며_기존_트랜잭션이_필수다() throws NoSuchMethodException {
        withdraw.publishUserWithdrawn(42L, Instant.EPOCH);
        verify(publisher).publish("user-withdrawn", "42", new UserWithdrawnEvent(42L));
        Transactional tx = OutboxUserWithdrawnEventPublisher.class
            .getMethod("publishUserWithdrawn", Long.class, Instant.class).getAnnotation(Transactional.class);
        assertThat(tx.propagation()).isEqualTo(Propagation.MANDATORY);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " \t ")
    void 빈_기기값은_본문에_null로_남긴다(String deviceId) {
        logout.publishUserLoggedOut(42L, "sid", deviceId, Instant.EPOCH);
        replace.publishSessionReplaced(42L, "old", "new", deviceId, deviceId, Instant.EPOCH);
        var loggedOut = new UserLoggedOutEvent(42L, null, "sid");
        var replaced = new SessionReplacedEvent(42L, null, "old", null);
        verify(publisher).publish("user-logged-out", "42", loggedOut);
        verify(publisher).publish("session-replaced", "42", replaced);
        JsonMapper json = new JsonMapper();
        assertThat(json.readTree(json.writeValueAsString(loggedOut))).isEqualTo(json.readTree("""
            {"userId":42,"deviceId":null,"sessionId":"sid"}
            """));
        assertThat(json.readTree(json.writeValueAsString(replaced))).isEqualTo(json.readTree("""
            {"userId":42,"oldDeviceId":null,"oldSessionId":"old","newDeviceId":null}
            """));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = " \t ")
    void 종료되는_세션이_없으면_거절한다(String sid) {
        assertThatIllegalArgumentException().isThrownBy(() -> logout.publishUserLoggedOut(42L, sid, null, Instant.EPOCH));
        assertThatIllegalArgumentException().isThrownBy(() ->
            replace.publishSessionReplaced(42L, sid, "new", null, null, Instant.EPOCH));
        verifyNoInteractions(publisher);
    }

    @Test
    void 회원번호가_없으면_모든_이벤트를_거절한다() {
        assertThatIllegalArgumentException().isThrownBy(() -> logout.publishUserLoggedOut(null, "sid", null, Instant.EPOCH));
        assertThatIllegalArgumentException().isThrownBy(() ->
            replace.publishSessionReplaced(null, "old", "new", null, null, Instant.EPOCH));
        assertThatIllegalArgumentException().isThrownBy(() -> withdraw.publishUserWithdrawn(null, Instant.EPOCH));
        assertThatIllegalArgumentException().isThrownBy(() -> pinLocked.publishPinLocked(null, Instant.EPOCH))
            .withMessage("회원 일련번호가 필요합니다.");
        verifyNoInteractions(publisher);
    }
}
