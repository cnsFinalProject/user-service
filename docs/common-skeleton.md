# 서비스 공통 뼈대

`com.br.common` 패키지와 `V1__common_tables.sql`은 user, contract, document, trade, notification, admin 여섯 서비스가 똑같이 갖는 부분이다. 이 저장소에서만 고치지 말고, 고칠 일이 생기면 여섯 서비스에 같이 반영한다. 기준은 API 명세 v0.6.9의 공통 규칙, 오류 코드, 내부·비동기 인터페이스 탭이다.

Java 21, Spring Boot 4.1.3, Spring Cloud 2025.1.5, Gradle 9.9.4가 팀 기준이다. DB는 JPA(Hibernate 7.4)와 Flyway, MariaDB를 쓰고, 이벤트는 Kafka로 보낸다. 서비스끼리 바로 물을 때는 OpenFeign을 쓴다.

## 들어 있는 것

### 웹

| 파일 | 하는 일 |
|---|---|
| `com/br/common/error/ErrorResponse` | 실패 응답 본문 `{code, message, fieldErrors, details, traceId}` |
| `com/br/common/error/ErrorCode`, `CommonErrorCode` | 오류 코드와 HTTP 상태. 서비스 전용 코드는 서비스에서 `ErrorCode`를 구현한 enum을 따로 만든다 |
| `com/br/common/error/BusinessException` | 업무 규칙으로 거절할 때 던진다. `details`를 같이 실을 수 있다 |
| `com/br/common/error/GlobalExceptionHandler` | 모든 예외를 위 모양으로 바꾼다. 입력 오류 400, 없는 주소 404, 예상 못 한 예외 500 |
| `com/br/common/web/TraceIdFilter` | gateway가 준 `X-Trace-Id`를 로그와 응답에 쓴다. 없으면 새로 만든다 |
| `com/br/common/web/GatewayHeaders` | gateway가 넘기는 헤더 이름 6개 |
| `com/br/common/web/OpenApiConfig` | Swagger 문서. `/swagger-ui.html`, `/v3/api-docs`. `@CurrentUser AuthUser`는 입력 칸에서 뺀다 |
| `com/br/common/auth/CurrentUser`, `AuthUser` | 컨트롤러 파라미터에 `@CurrentUser AuthUser user`를 쓰면 헤더로 채워 준다. `X-User-Id`가 없으면 401 |
| `com/br/common/page/CursorPage` | 목록 응답 `{items, nextCursor}`. size + 1개를 읽어 넘기면 다음 쪽 여부를 판단한다 |

성공 응답은 명세대로 봉투 없이 결과 객체를 그대로 돌려준다. 그래서 성공용 공통 클래스는 두지 않았다.

### DB

| 파일 | 하는 일 |
|---|---|
| `src/main/resources/db/migration/V1__common_tables.sql` | 모든 서비스가 같이 갖는 표 세 개: `outbox_event`, `processed_event`, `shedlock` |
| `com/br/common/persistence/BaseTimeEntity` | `created_at`, `updated_at`을 UTC `Instant`로 채운다 |
| `com/br/common/persistence/ConditionalUpdate` | 조건부 상태 변경의 바뀐 줄 수를 확인한다. 0줄이면 409 `INVALID_STATE`와 `details.status` |
| `com/br/common/persistence/SchedulingConfig` | `@Scheduled`를 켜고 ShedLock으로 여러 Pod 중 하나만 돌게 한다 |

### 이벤트

| 파일 | 하는 일 |
|---|---|
| `com/br/common/event/EventPublisher` | 이벤트를 보낸다. 실제로는 같은 트랜잭션에서 `outbox_event`에 한 줄을 쓴다. 트랜잭션 밖에서 부르면 예외가 난다 |
| `com/br/common/event/OutboxRelay` | 1초마다 `PENDING` 줄을 id 순서로 Kafka에 내보내고 `PUBLISHED`로 바꾼다. 한 건이 실패하면 거기서 멈추고 다음 차례에 다시 한다 |
| `com/br/common/event/ProcessedEvents` | 받은 이벤트가 처음인지 본다. 두 번째면 `false` |
| `com/br/common/event/KafkaCommonConfig` | 리스너가 실패하면 1초 간격으로 3번 다시 하고, 그래도 안 되면 `<토픽>.DLT`로 보낸다. 받은 이벤트의 traceId를 로그에 찍는다 |

Kafka 메시지 모양은 다음과 같다.

- 토픽은 명세의 이벤트 이름 그대로다(`disburse-requested`, `transfer-result`).
- 키는 계약 이벤트면 contractId, 세션 이벤트면 userId다. 같은 키는 보낸 순서대로 받는다.
- 본문은 명세 이벤트 탭의 내용 칸 필드만 담은 JSON이다.
- `eventId`와 `traceId`는 본문이 아니라 Kafka 헤더에 싣는다.

### 서비스 사이 호출 (OpenFeign)

| 파일 | 하는 일 |
|---|---|
| `com/br/common/client/FeignCommonConfig` | `com.br` 아래의 `@FeignClient`를 모두 찾고, 아래 두 가지를 모든 클라이언트에 건다 |
| `com/br/common/client/GatewayHeaderRelay` | 부를 때 `X-Trace-Id`와 gateway가 붙인 사용자 헤더를 그대로 넘긴다. 그래서 받는 쪽도 `@CurrentUser`를 쓸 수 있다. 요청 밖(Kafka 소비, `@Scheduled`)에서는 traceId만 넘긴다 |
| `com/br/common/client/InternalApiErrorDecoder` | 상대가 4xx로 답하면 `InternalApiException`으로 코드, 상태, 문장, details를 그대로 싣는다. 5xx는 503 `UPSTREAM_UNAVAILABLE`, 명세 모양이 아닌 4xx는 500 |
| `com/br/common/client/InternalApiException` | 잡지 않으면 상대가 보낸 오류가 그대로 앱에 나간다. 다르게 답해야 하면 잡아서 바꾼다 |

시간 제한은 `application.yml`의 `spring.cloud.openfeign.client.config.default`에 있다. 연결 1초, 응답 2초다. 시간이 넘거나 연결이 안 되면 503 `UPSTREAM_UNAVAILABLE`로 답한다. 실패한 호출을 다시 보내지 않는다. PIN 승인 토큰처럼 한 번만 써야 하는 호출이 있어서다. 다른 시간이 필요한 대상은 클라이언트 이름으로 따로 적는다(예: document의 원문 PDF 만들기는 5초). HTTP 연결은 Apache HttpClient 5(`feign-hc5`)로 맺는다.

### 설정과 실행

`application.yml`은 환경 변수로 값을 받는다. 이름은 `.env.example`에 있고 값은 저장소에 넣지 않는다. 상태 확인은 `/actuator/health`이고, 종료할 때는 처리 중인 요청을 마치고 내려간다. Dockerfile은 `eclipse-temurin:21-jre`를 쓴다.

## JPA를 쓸 때 지킬 것

이 다섯 가지는 설정이나 공통 코드로 이미 걸어 두었거나, 리뷰에서 확인한다.

1. **상태 바꾸기는 업데이트 쿼리로 한다.** 엔티티를 읽어 `setStatus` 하는 방식은 동시에 들어온 두 요청이 둘 다 성공할 수 있다. `@Modifying` 쿼리에 `where status = :from`을 걸고 `ConditionalUpdate.require`로 바뀐 줄 수를 확인한다. 협상 차례처럼 version을 대조하는 곳만 `@Version`을 쓴다.
2. **표는 Flyway SQL로 만든다.** `ddl-auto: validate`라서 엔티티와 표가 다르면 앱이 뜨지 않는다. V1은 공통 표이고 서비스 표는 V2부터 쓴다. 한 번 올라간 마이그레이션 파일은 고치지 않고 새 번호로 더한다.
3. **open-in-view는 꺼져 있다.** 응답 DTO는 서비스 계층의 트랜잭션 안에서 다 만들어서 넘긴다.
4. **다른 엔티티는 id로만 참조한다.** `@ManyToOne`, `@OneToMany`로 엔티티를 엮지 않는다. 연관관계가 꼭 필요하면 리뷰에서 먼저 이야기한다. 다른 서비스의 데이터는 당연히 id만 가진다.
5. **중복 키로 막는 저장은 예외에 기대지 않는다.** JPA `save`에서 중복 키 예외가 나면 트랜잭션 전체가 롤백 대상이 된다. `processed_event`처럼 `insert ignore` 네이티브 쿼리로 넣고 바뀐 줄 수로 판단하거나, 별도 트랜잭션에서 처리한다. 멱등 키를 다룰 trade가 여기에 해당한다.

금액은 원 단위 정수라 `long`으로 다루고, 시각은 `Instant`(UTC), 날짜는 `LocalDate`(한국 날짜)로 다룬다.

## 쓰는 모습

상태를 바꾸고 이벤트를 보낸다.

```java
@Modifying(clearAutomatically = true, flushAutomatically = true)
@Query("update Contract c set c.status = :to where c.id = :id and c.status = :from")
int changeStatus(long id, ContractStatus from, ContractStatus to);
```

```java
@Transactional
public void startDisburse(AuthUser user, long contractId, ...) {
    ConditionalUpdate.require(
            contractRepository.changeStatus(contractId, CONCLUDED, DISBURSING),
            () -> contractRepository.findStatus(contractId));
    eventPublisher.publish("disburse-requested", String.valueOf(contractId), new DisburseRequested(...));
}
```

다른 서비스에 바로 묻는다. 주소는 환경 변수로 받는다.

```java
@FeignClient(name = "user", url = "${USER_SERVICE_URL:http://localhost:8081}")
public interface UserClient {

    @GetMapping("/internal/users/{userId}/summary")
    UserSummary summary(@PathVariable long userId);
}
```

이벤트를 받는다.

```java
@KafkaListener(topics = "transfer-result")
@Transactional
public void on(ConsumerRecord<String, String> record) {
    if (!processedEvents.firstTime(record)) {
        return;
    }
    TransferResult event = jsonMapper.readValue(record.value(), TransferResult.class);
    ...
}
```

업무 처리가 실패해 롤백되면 `processed_event` 줄도 같이 사라진다. 그래서 다시 받았을 때 다시 처리한다.

## 아직 넣지 않은 것

| 항목 | 먼저 정할 것 |
|---|---|
| 서비스별 포트, DB 이름 | 로컬 포트 표 (infrastructure 저장소). 로컬 MariaDB는 인프라 Compose에 맞춰 `localhost:3307`을 기본값으로 둔다 |
| 내부 호출 인증 | 명세의 서비스 토큰(가안). 정해지면 `GatewayHeaderRelay` 옆에 넣는다 |
| Kafka 토픽 만들기 | 운영에서는 토픽 자동 생성을 끄고 인프라가 파티션 수와 함께 만든다(가안). DLT 알람도 인프라 쪽 |
| 표 이름 | 팀 DB 테이블 정의서의 공통 표 이름과 맞춘다. 지금은 `outbox_event`, `processed_event`, `shedlock` |
