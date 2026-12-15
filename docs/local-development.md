# user-service 로컬 실행

## 준비

- JDK 21 (Temurin)
- Docker Desktop. 테스트가 MariaDB와 Kafka 컨테이너를 띄운다.
- 로컬 MariaDB, Valkey, Kafka는 infrastructure 저장소의 `local/compose.yaml`로 띄운다. 방법은 그 저장소의 `local/README.md`를 따른다.

## 실행

서비스 저장소 루트에서 실행한다.

```powershell
.\gradlew.bat test
.\gradlew.bat bootRun
```

macOS, Linux에서는 `./gradlew test`, `./gradlew bootRun`을 쓴다. IntelliJ에서는 `local` 프로필로 `UserServiceApplication`을 실행한다. Compose 없이 컨테이너로 바로 띄워 보려면 테스트 폴더의 `TestUserServiceApplication`을 실행한다.

| 서비스 | 로컬 포트 | 상태 확인 | API 문서 |
| --- | --- | --- | --- |
| `user-service` | 8081 | `/actuator/health` | `/swagger-ui.html` |

## 환경 변수

`application.yaml`은 아래 환경 변수로 값을 받는다. 이름은 `.env.example`에 있고 값은 저장소에 넣지 않는다. 비워 두면 로컬 Compose 기준 기본값을 쓴다.

| 이름 | 기본값 |
| --- | --- |
| `SERVER_PORT` | `8081` |
| `DB_URL` | `jdbc:mariadb://localhost:3307/user` |
| `DB_USERNAME` | `user` |
| `DB_PASSWORD` | 없음 |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` |

컨테이너 이미지 안에서는 `SERVER_PORT=8080`으로 뜬다. 공통 코드와 규칙은 [공통 뼈대](common-skeleton.md)에 있다.
