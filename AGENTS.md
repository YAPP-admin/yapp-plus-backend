# YAPP Plus Backend Agent Rules

이 파일은 저장소 전체에 적용되는 최상위 로컬 작업 규칙이다.

## 1. 지침 우선순위와 하네스

충돌 시 다음 순서를 따른다.

1. 현재 사용자의 직접 지시
2. 이 저장소의 `AGENTS.md`
3. 저장소 내부 문서와 작업 규칙
4. Obsidian AI Agents 공통 하네스
5. 작업별 task note
6. 개인 Codex skills

저장소 작업을 시작할 때 다음을 수행한다.

1. 이 파일과 작업 범위 안의 추가 `AGENTS.md`를 읽는다.
2. `/Users/jung-yonghun/Documents/Obsidian Vault/AI Agents/00 Common/Harness/`에서 작업에 필요한 운영 모델, 경계 우선순위, Codex 세션 프로토콜, 작업 생명주기를 읽는다.
3. 명시된 task note가 있으면 읽는다. 명시되지 않은 복잡한 작업은 `/Users/jung-yonghun/Documents/Obsidian Vault/AI Agents/10 Projects/yappplus/tasks/`에 task note를 생성하거나 생성을 제안한다.
4. 구조·행위·계약이 바뀌는 작업은 구현 전에 `00 Common/Rubrics/Plan Weakness Rubric.md`로 계획을 검토한다.
5. 완료 전에는 `00 Common/Rubrics/Completion Checklist.md`를 적용한다. 설정, 로그, URL, 자격 증명 또는 운영 출력이 포함되면 `Security Sensitive Data Checklist.md`도 적용한다.

공통 하네스와 개인 skill은 이 파일의 모듈 경계, 테스트, 안전 규칙을 약화하거나 우회할 수 없다. 하네스 파일에 접근할 수 없으면 그 사실을 보고하고 이 파일을 기준으로 계속 진행한다.

## 2. 모듈 책임

- `root`: 소스가 없는 Gradle 집계 프로젝트다. 플러그인 버전, 저장소, 그룹/버전, JVM/Kotlin 및 공통 테스트 정책만 관리한다.
- `api`: Spring Boot 실행 및 composition root다. Controller, HTTP 요청/응답 DTO, 직렬화, validation, HTTP 인증 필터, 예외 응답 변환을 소유한다.
- `application`: 프레임워크 중립적인 유스케이스, inbound port, outbound port와 유스케이스 계약을 소유한다.
- `domain`: 엔티티, Aggregate, 값 객체, 도메인 서비스, 도메인 정책과 불변식을 소유한다.
- `infra`: JPA, Flyway, JDBC, 외부 API/OIDC client 등 outbound adapter와 기술 구현을 소유한다.

`global` 또는 `core` 모듈을 기본 공용 저장소로 만들지 않는다. 새 공용 모듈은 구체적인 책임, 소유 타입, 소비 모듈, 허용 의존 방향과 기존 모듈에 둘 수 없는 이유를 계획 검토에서 승인받은 뒤 추가한다.

## 3. 허용 의존 방향

허용되는 프로젝트 의존성은 다음과 같다.

```text
api         --implementation--> application
api         --runtimeOnly-----> infra
application --api-------------> domain
infra       --implementation--> application
infra       --implementation--> domain
domain      ------------------> (내부 프로젝트 의존성 없음)
```

- `domain`은 다른 내부 모듈과 Spring, Web, JPA, DB 또는 외부 SDK에 의존하지 않는다.
- `application`은 `api`나 `infra`에 의존하지 않는다.
- `infra`는 `api`에 의존하지 않는다.
- `api`는 infra 구현 타입을 import하거나 직접 호출하지 않는다. 실행 패키징과 Spring 런타임 조립을 위해서만 `runtimeOnly(project(":infra"))`를 사용한다.
- Spring이 검색해야 하는 모든 컴포넌트는 composition root인 `backend.yappplus` 하위 패키지에 둔다. 첫 infra adapter를 추가할 때 실제 Spring context에서 해당 구현이 연결되는 테스트를 함께 추가한다.

## 4. Gradle 의존성 규칙

- 라이브러리는 실제 사용하는 가장 작은 모듈의 `build.gradle.kts`에 선언한다.
- 루트 `build.gradle.kts`의 `subprojects`에 Web, JPA, Flyway, Security 같은 애플리케이션 의존성을 일괄 추가하지 않는다.
- 버전과 BOM은 중앙에서 정렬할 수 있지만, 라이브러리 사용 여부는 각 모듈이 직접 선언한다.
- 기본 configuration은 `implementation`이다.
- 소비 모듈이 공개 시그니처의 타입을 컴파일해야 할 때만 `api`를 사용한다. `application`의 공개 UseCase/Port가 domain 타입을 사용하므로 `application -> domain`은 `api`다.
- 런타임 구현체와 JDBC driver처럼 컴파일 시 필요 없는 항목은 `runtimeOnly`를 사용한다.
- annotation처럼 컴파일에만 필요한 항목은 `compileOnly`를 사용한다.
- 테스트 의존성은 테스트를 소유한 모듈에만 선언한다.
- Spring Boot 플러그인은 실행 모듈인 `api`에만 적용한다.
- Kotlin Spring/JPA 플러그인과 JPA all-open 설정은 실제 Spring/JPA 타입을 소유하는 모듈에만 적용한다.
- 사용처가 없는 의존성을 미리 추가하지 않는다.

## 5. 인터페이스와 모델 경계

- inbound use case와 outbound port 인터페이스는 호출하고 필요로 하는 `application`이 소유한다.
- 도메인 자체 정책을 표현하는 인터페이스만 `domain`이 소유한다.
- port 구현체, JPA repository, persistence entity와 외부 SDK adapter는 `infra`가 소유한다.
- Controller와 API DTO는 `api`가 소유한다.
- API DTO, JPA entity, 외부 SDK 모델을 application/domain 계약으로 노출하지 않는다.
- infra가 domain 타입을 저장하거나 복원하면 명시적인 mapper 또는 adapter 경계를 둔다.

## 6. 예외와 오류 변환

- 도메인 불변식과 비즈니스 규칙 위반은 `domain` 예외로 표현한다. HTTP 상태, DB 코드, 벤더 타입을 포함하지 않는다.
- 유스케이스 실패와 port 계약 수준의 실패는 `application`에서 표현한다. 특정 DB나 외부 SDK 예외를 타입으로 노출하지 않는다.
- `infra`는 SQLException, JPA 및 외부 SDK 같은 벤더 예외를 경계 안에서 포착하고 domain/application이 이해하는 오류로 변환한다.
- infra/vendor 예외는 port 밖으로 누출하지 않는다.
- `api`는 domain/application 오류를 HTTP 상태와 오류 응답으로 변환한다. `api`는 infra/vendor 예외를 직접 참조하거나 매핑하지 않는다.
- 모든 계층의 예외를 상속시키기 위한 `GlobalException`이나 `CoreException`을 만들지 않는다. 공통 타입은 실제 공유 계약이 확인된 후 소유 모듈을 정한다.

## 7. DB, Flyway와 설정

- JPA, Flyway, JDBC driver와 DB별 라이브러리는 `infra`만 소유한다.
- Flyway migration은 `infra/src/main/resources/db/migration/`에 두고 Flyway 명명 규칙을 따른다.
- 이미 적용된 versioned migration은 수정하지 않는다. 변경은 새 forward migration으로 추가한다.
- 파괴적인 Flyway clean을 자동으로 실행하지 않는다.
- URL, 사용자명, 비밀번호, 토큰과 인증서는 소스 및 task note에 기록하지 않는다. 환경 변수 또는 승인된 secret 관리 수단을 사용한다.
- `application-db.yml`에는 비밀이 아닌 공통 DB/Flyway 설정만 둔다. 환경별 접속 정보는 외부 설정으로 주입한다.

## 8. 테스트와 검증

- `domain`: 프레임워크 없는 단위 테스트로 규칙과 불변식을 검증한다.
- `application`: fake/mock port를 사용해 유스케이스를 검증한다.
- `infra`: repository, migration, mapper와 외부 adapter 통합을 검증한다. DB 통합 테스트는 격리된 테스트 DB 또는 Testcontainers를 사용한다.
- `api`: Controller/serialization/error mapping 테스트와 필요한 Spring context 테스트를 소유한다.
- 테스트는 다음 범주를 구분한다.
  - `unit`: Spring context와 DB를 사용하지 않는다.
  - `slice`: Controller 또는 persistence처럼 필요한 Spring 구성만 로드한다.
  - `integration`: infra adapter와 실제 외부 기술 경계를 검증한다.
  - `acceptance`: `api` 모듈에서 공개 HTTP 경계부터 실제 application/infra/DB까지 검증한다.
- Kotlin 테스트는 Kotest를 기본으로 사용한다. 시나리오, 상태 전이와 유스케이스는 `BehaviorSpec`을 기본 스타일로 사용하고, 값 객체 validation, mapper, serialization처럼 Given-When-Then이 의미를 더하지 않는 독립 규칙은 `FunSpec`을 허용한다.
- 단위 테스트에는 Spring extension이나 Spring annotation을 추가하지 않는다. Spring context가 필요한 테스트만 Kotest Spring extension과 Spring Test를 사용한다.
- Fixture Monkey는 테스트 결과에 영향을 주지 않는 유효 데이터 생성과 생성 규칙 재사용에 사용한다. 결과를 결정하는 조건과 경계값은 테스트에서 명시하며, 무작위 값에 숨기지 않는다.
- Fixture Monkey의 Kotlin property reference API를 우선 사용한다. 문자열 property path를 기본으로 사용하지 않는다. 무작위 탐색이 필요한 테스트는 property test로 분리하고 실패 시 사용된 seed를 기록해 재현한다.
- fixture는 대상 모델을 소유한 모듈의 테스트 소스에 둔다. 전역 `test-support` 모듈을 기본으로 만들지 않고, 다른 모듈에서 실제 재사용할 때만 생산 코드와 같은 의존 방향을 따르는 Gradle test fixture를 검토한다.
- API 인수 테스트는 infra 구현 타입을 import하지 않고 HTTP 요청과 응답을 기준으로 검증한다. 실제 endpoint가 생길 때 추가하며 의미 없는 공통 scaffold를 미리 만들지 않는다.
- PostgreSQL을 사용하는 integration/acceptance 테스트는 로컬과 CI 모두 PostgreSQL Testcontainers를 사용한다. H2를 PostgreSQL 대체물로 사용하지 않는다.
- DB 테스트 속도를 위해 컨테이너를 테스트마다 재시작하지 않는다. Spring 기반 테스트에서는 가능하면 컨테이너를 Spring bean으로 관리하고 동일한 context 구성을 유지해 Spring TestContext와 컨테이너를 재사용한다.
- 공유 DB를 사용하는 테스트는 실행 순서나 이전 테스트 데이터에 의존하지 않도록 명시적으로 격리한다. 격리가 검증되지 않은 상태에서 병렬 실행을 활성화하지 않는다.
- 로컬 빠른 피드백에는 변경 모듈의 단위 테스트를 우선 실행할 수 있지만, 완료 전에는 변경 범위의 integration/acceptance 테스트까지 실행한다. 컨테이너 이미지와 주요 테스트 도구 버전은 고정하고 Gradle build cache를 활용한다.
- 의존성 변경 시 compile/runtime classpath를 모두 확인해 금지된 의존성 누출을 검사한다.
- 최소 완료 검증은 변경 범위에 맞는 테스트, `./gradlew :api:bootJar`, `git diff --check`, 최종 diff/status 확인이다.
- 실행하지 못한 검증은 이유와 남은 위험을 task note와 최종 보고에 남긴다.

## 9. 기능 개발 이슈 프로세스

기능 개발은 GitHub Issue를 작업의 요구사항 원본으로 사용한다. Issue는 구현 계획 그 자체가 아니며, 구현 전에 Obsidian task note와 계획 검토로 구체화한다.

- 정책, 사용자 흐름, UX/API 결정, 여러 모듈, DB schema 또는 외부 연동처럼 결정·영향 범위가 큰 기능은 다음 순서를 따른다.
  1. **기획 이슈**를 먼저 작성해 사용자 시나리오, 정책, 수용 기준(acceptance criteria), 범위 밖 항목, UX/API 결정을 확정한다.
  2. 기획 이슈를 상위 이슈로 연결한 **구현 계획 이슈**를 작성한다. 구현 이슈에는 모듈 영향도, DB migration, API 계약, 테스트 기준, 완료 조건을 명시한다.
  3. 구현 이슈를 입력으로 task note를 만들고, 대안 검토와 계획 리뷰를 통과한 뒤 구현한다.
  4. 구현 브랜치와 PR은 구현 이슈에 연결한다. 구현 이슈가 닫힌 뒤 기획 이슈는 수용 기준 검증 및 릴리스 기준에 따라 닫는다.
- 단순 버그 수정이나 요구사항이 명확한 CRUD 변경처럼 정책·계약·구조적 결정이 없는 작은 작업은 기획 이슈를 생략할 수 있다. 이 경우 구현 이슈 하나와 task note 하나로 진행한다.
- 기획 이슈가 필요한지 불명확하면 두 이슈로 분리한다. 기능 개발을 시작하기 전에 사용자 또는 담당자가 이슈 구분을 확정하지 못하면 구현을 시작하지 않고 결정을 요청한다.
- 각 이슈는 제목, 목표, 수용 기준, 범위 밖 항목과 관련 이슈 링크를 포함한다. 구현 이슈는 기획 이슈의 요구사항을 중복 복사하지 않고 링크하며, 구현·검토에 필요한 기술적 결정과 검증 기준만 추가한다.
- GitHub Issue가 작업의 출발점이면 Obsidian 공통 하네스의 `05 GitHub Issue Intake Protocol.md`를 적용한다. 이슈 번호 기반 브랜치 형식은 이 파일 또는 저장소 규칙에서 별도로 정할 때만 강제한다.

## 10. Git과 안전

- 기존 dirty worktree와 사용자 변경을 보존한다. 관련 없는 파일을 수정하거나 되돌리지 않는다.
- `git reset --hard`, 광범위 삭제, 강제 push 같은 파괴적 명령은 명시적 승인 없이 실행하지 않는다.
- 사용자가 요청하지 않은 commit, push, PR, 배포를 수행하지 않는다.
- 배포와 운영 환경 변경은 별도 사용자 승인 및 저장소 규칙이 있을 때만 수행한다.
- git 의 커밋 메시지는 '커밋 타입: 타이틀'의 형태로 작성하되 커밋 타입은 영어로, 타이틀은 해당 커밋 작업의 핵심 내용을 한글로 작성한다.
