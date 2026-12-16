# user-service 로컬 실행

**기능 명세서 작성 전 초안 · GitHub 저장소 초기 구성**

## 실행

실행 환경과 프로젝트 초기화가 끝나면 서비스 저장소 루트에서 실행합니다. 연동 서비스는 [서비스 경계](architecture/overview.md)에서 확인합니다.

Java 17과 Gradle Wrapper를 적용할 때의 명령입니다.

```powershell
.\gradlew.bat build
.\gradlew.bat bootRun
```

macOS·Linux에서는 `./gradlew build`, `./gradlew bootRun`을 사용합니다.

| 서비스 | 로컬 포트(`local` 프로필) | 상태 확인 |
| --- | --- | --- |
| `user-service` | 8081 | Actuator 구성 후 `/actuator/health` |

`local` 프로필은 이 포트로 뜹니다. gateway의 local 설정이 이 포트로 요청을 보냅니다. 다른 포트가 필요하면 `SERVER_PORT`를 줍니다.

## DB (로컬)

표는 Flyway가 만든다. 서비스가 켜질 때 `src/main/resources/db/migration`의 파일을 차례로 올린다(V1 공통 표, V2 이 서비스의 표).

1. infrastructure 저장소 `local` 폴더에서 `docker compose up -d mariadb`로 앱 DB를 띄운다. 처음이거나 DB 계정이 바뀐 뒤라면 그 폴더 README의 "표가 바뀌었을 때" 절 순서로 볼륨을 다시 만든다.
2. `local` 프로필과 DB 비밀번호를 주고 실행한다. 비밀번호는 infrastructure `local/.env`의 `LOCAL_DB_PASSWORD` 값이다. DB 포트를 바꿨다면 `LOCAL_DB_PORT`도 준다.
   - IntelliJ: 실행 설정의 Active profiles에 `local`, Environment variables에 `LOCAL_DB_PASSWORD=<값>`
   - 명령줄: `$env:LOCAL_DB_PASSWORD='<값>'; .\gradlew.bat bootRun --args='--spring.profiles.active=local'`
3. 처음 켜면 로그에 `Successfully applied 2 migrations`가 나온다. 표는 `user_mig` 계정이 만들고, 서비스는 `user_app` 계정으로 데이터만 읽고 쓴다.

- Compose 없이 띄우려면 테스트 쪽 `TestUserServiceApplication`을 실행한다(명령줄 `.\gradlew.bat bootTestRun`). Docker로 임시 MariaDB를 띄워 같은 파일을 올린다.
- migration 파일은 DB 담당이 원본 스키마에서 만든다. develop에 들어간 파일은 고치지 않는다(이미 올린 DB가 체크섬이 달라 뜨지 않는다). 표를 바꿔야 하면 DB 담당에게 요청하고, 바뀐 부분은 `V3__설명.sql`처럼 새 번호 파일로 더한다.

## 환경 변수와 배포

로컬 연동은 서비스 설정 또는 팀 Compose 설정에서 주입합니다. 컨테이너와 배포 설정은 운영 문서에서 합의한 방식으로 관리합니다. 비밀값은 실행 환경에서 주입하고 저장소에는 필요한 이름만 기록합니다.
