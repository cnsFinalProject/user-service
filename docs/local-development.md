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

| 서비스 | 기존 로컬 포트 참고 | 상태 확인 |
| --- | --- | --- |
| `user-service` | 8081 | Actuator 구성 후 `/actuator/health` |

실행 포트는 `SERVER_PORT`로 조정할 수 있습니다. 로컬 설정과 연동 기동 방법은 실행 골격 구현 때 맞춥니다.

## 환경 변수와 배포

로컬 연동은 서비스 설정 또는 팀 Compose 설정에서 주입합니다. 컨테이너와 배포 설정은 운영 문서에서 합의한 방식으로 관리합니다. 비밀값은 실행 환경에서 주입하고 저장소에는 필요한 이름만 기록합니다.
