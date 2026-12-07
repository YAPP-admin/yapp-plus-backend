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
2. 로컬 정책 진입점인 `.agents/policies/INDEX.md`가 있으면 읽고, 작업 유형에 따라 그 문서가 지정하는 정책을 추가로 읽는다.
3. `/Users/jung-yonghun/Documents/Obsidian Vault/AI Agents/00 Common/Harness/`에서 작업에 필요한 운영 모델, 경계 우선순위, Codex 세션 프로토콜, 작업 생명주기를 읽는다.
4. 명시된 task note가 있으면 읽는다. 명시되지 않은 복잡한 작업은 `/Users/jung-yonghun/Documents/Obsidian Vault/AI Agents/10 Projects/yappplus/tasks/`에 task note를 생성하거나 생성을 제안한다.
5. 구조·행위·계약이 바뀌는 작업은 구현 전에 `00 Common/Rubrics/Plan Weakness Rubric.md`로 계획을 검토한다.
6. 완료 전에는 `00 Common/Rubrics/Completion Checklist.md`를 적용한다. 설정, 로그, URL, 자격 증명 또는 운영 출력이 포함되면 `Security Sensitive Data Checklist.md`도 적용한다.

### 로컬 정책 하네스

- `.agents/policies/`는 이 저장소의 로컬 전용 정책 아카이브이며 Git에 포함하지 않는다.
- `INDEX.md`를 정책 조회의 단일 진입점으로 사용하고, 거기에 등록된 활성 정책 중 현재 작업 범위에 해당하는 문서만 읽는다.
- 계획과 설계에는 적용한 정책과 준수 방법을 반영한다. 구현과 검증 중에도 정책 위반 여부를 확인하며, 정책에 위반되는 설계나 변경을 진행하지 않는다.
- 로컬 정책은 위 우선순위의 `저장소 내부 문서와 작업 규칙`에 해당한다. 현재 사용자의 직접 지시나 이 `AGENTS.md`와 충돌하면 상위 지침을 따르고 충돌 내용을 사용자에게 보고한다.
- `INDEX.md`가 없거나 필요한 정책 파일을 읽을 수 없으면 그 사실과 영향 범위를 보고한다. 안전, 보안, 배포, 파괴적 변경 등 필수 판단에 필요한 정책이 누락된 경우에는 추측해서 진행하지 않는다.
- 로컬 정책은 이 파일의 모듈 경계, 테스트, 안전 및 승인 규칙을 약화하거나 우회할 수 없다.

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
- Kotest의 `test`/`given`/`when`/`then` 표시명과 일반 테스트 메서드명은 원칙적으로 한글 목적형으로 작성한다. 조건, 행위와 기대 결과가 즉시 드러나게 구체적으로 이름 짓고 `성공한다` 또는 `실패한다`만 단독으로 사용하지 않는다. OIDC, PostgreSQL, Flyway처럼 통용되는 표준 기술명과 실제 코드 식별자는 명확성에 필요한 경우 유지할 수 있다.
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
  4. 구현은 최신 `origin/dev`에서 분기한 작업 브랜치에서 진행하고, 검증 후 `dev`를 base로 하는 PR을 생성해 병합한다. `dev`에서 직접 구현하거나 일반 개발 commit을 직접 push하지 않는다. 관련 commit, task note와 PR을 구현 이슈에 연결하며, 일반 릴리스 PR과 hotfix PR도 해당 이슈에 연결한다. 구현과 검증이 끝난 뒤 아래의 이슈 종료 절차를 따른다.
- 단순 버그 수정이나 요구사항이 명확한 CRUD 변경처럼 정책·계약·구조적 결정이 없는 작은 작업은 기획 이슈를 생략할 수 있다. 이 경우 구현 이슈 하나와 task note 하나로 진행한다.
- 기획 이슈가 필요한지 불명확하면 두 이슈로 분리한다. 기능 개발을 시작하기 전에 사용자 또는 담당자가 이슈 구분을 확정하지 못하면 구현을 시작하지 않고 결정을 요청한다.
- 각 이슈는 제목, 목표, 수용 기준, 범위 밖 항목과 관련 이슈 링크를 포함한다. 구현 이슈는 기획 이슈의 요구사항을 중복 복사하지 않고 링크하며, 구현·검토에 필요한 기술적 결정과 검증 기준만 추가한다.
- GitHub Issue가 작업의 출발점이면 Obsidian 공통 하네스의 `05 GitHub Issue Intake Protocol.md`를 적용한다. 이슈 번호 기반 브랜치 형식은 이 파일 또는 저장소 규칙에서 별도로 정할 때만 강제한다.

### 구현 완료와 이슈 종료

- 기능 구현, 필수 검증과 task note 갱신이 끝나고 작업 PR이 `dev`에 병합되어 관련 변경이 원격 `dev`에 반영된 사실을 확인한 뒤에만 이슈를 종료한다. 작업 브랜치 push와 PR 생성만 끝난 상태는 `PR 검토 대기`로 기록하고, 기능 완료 코멘트를 남기거나 이슈를 닫지 않는다. 사용자가 명시적으로 승인한 단일 직접 반영 작업은 그 승인 범위의 원격 반영을 확인한 뒤 종료할 수 있다.
- 기획 이슈와 이를 상위 이슈로 연결한 구현 계획 이슈가 함께 있으면, 완료 코멘트는 기획 이슈에 한 번만 대표로 남긴다. 코멘트에는 구현 계획 이슈 링크, 병합된 PR 링크와 원격 `dev`에서 확인 가능한 관련 commit 또는 merge/squash commit SHA, 주요 구현 내용과 검증 결과를 포함한다.
- 구현 계획 이슈에는 동일한 완료 코멘트를 중복해서 남기지 않고 close만 한다. 구현 계획 이슈를 닫은 뒤 기획 이슈의 수용 기준 충족 여부를 확인하고, 대표 완료 코멘트를 남긴 다음 기획 이슈를 close한다.
- 기획 이슈 없이 구현 이슈 하나로 진행한 작업은 해당 구현 이슈에 병합된 PR 링크와 원격 반영 commit SHA, 주요 구현 내용과 검증 결과를 코멘트한 뒤 close한다. 단일 직접 반영 예외에서는 PR 대신 해당 사용자 승인과 원격 commit을 기록한다.
- 여러 commit이 있으면 기능 완료 범위를 구성하는 commit만 시간순으로 기록한다. 관련 없는 commit, 로컬 전용 commit 또는 `dev`에 반영되지 않은 작업 브랜치 commit은 완료 코멘트에 포함하지 않는다. Squash merge를 사용했다면 실제 원격 반영 SHA와 PR을 기준으로 기록한다.

## 10. 브랜치와 동시 작업 정책

팀 협업을 위해 일반 작업은 최신 `origin/dev`를 기준으로 만든 작업 브랜치에서 수행하고 PR로 `dev`에 통합한다. 여기서 base는 작업의 분기점과 PR 대상이며, GitHub 저장소의 기본 브랜치 설정을 변경한다는 뜻이 아니다.

### 브랜치 역할

- `dev`: 일반 기능, 버그 수정, 리팩터링과 문서 변경을 PR로 통합하는 브랜치다. 일반 작업을 `dev`에서 직접 구현하거나 commit/push하지 않는다.
- 작업 브랜치: 최신 `origin/dev`에서 분기해 한 이슈 또는 독립 작업 단위의 구현·검증을 수행하고, 같은 원격 작업 브랜치로 push한다. Codex의 기본 이름은 `codex/<issue-or-date>-<slug>`이며, 사람 작업자의 브랜치명은 팀 규칙을 따른다.
- 일반 작업 PR의 base는 `dev`다. 작업 브랜치에서 검증을 완료하고 PR 리뷰 및 기존 사용자 승인 게이트를 거쳐 병합한다.
- `main`: 배포·릴리스 기준 브랜치다. 일반 개발 commit을 직접 만들거나 직접 push하지 않는다.
- 일반 릴리스는 `dev -> main` PR로만 승격한다. 릴리스 전 필수 검증과 task note 완료 기록을 남긴다.
- 사용자가 특정 저장소 관리 작업을 `dev` 또는 `main`에 직접 반영하도록 명시적으로 지시할 수 있다. 이 승인은 명시된 단일 작업과 파일 범위에만 유효하며 이후 일반 작업의 선례나 상시 권한으로 해석하지 않는다.
- `dev`가 아직 없다면 dirty worktree와 `main` 분기 상태를 먼저 별도 작업에서 정리한다. 이후 최신 `origin/main`을 기준으로 `dev`를 만들며, 원격 `dev` 최초 생성은 사용자의 명시적 승인을 받아 수행한다.

### 쓰기 작업 시작 전 점검

파일을 수정하기 전에 다음을 확인한다.

1. 일반 작업의 현재 브랜치가 `dev`/`main`이 아닌 해당 작업 전용 브랜치인지, 최신 `origin/dev`에서 분기했는지 확인한다. Hotfix는 아래 별도 흐름을 따른다.
2. `git status`, 현재 브랜치와 upstream, base 대비 분기 상태 및 추가 worktree를 확인한다. 작업 브랜치를 새로 만들었으면 아직 원격 upstream이 없는 상태임을 기록한다.
3. task note의 상태와 소유 작업을 확인하고, 사용 가능한 Codex agent/thread 정보에서 다른 쓰기 작업과 파일 소유권이 겹치는지 확인한다.
4. 현재 변경이 이 task의 이전 세션에서 만들어졌다는 근거가 있으면 이어서 진행할 수 있다.
5. 출처가 불명확하거나 다른 task 소유인 dirty 변경, 같은 작업 브랜치/worktree의 다른 writer, 조정되지 않은 파일 소유권 중복이 있으면 새 쓰기 작업을 시작하지 않는다.

원격 상태 확인을 위한 fetch는 읽기 목적에 한해 수행할 수 있다. pull, merge, rebase, branch switch, commit, push, PR 생성과 병합은 기존 사용자 승인 게이트를 따른다. dirty worktree에서 자동으로 pull하거나 branch를 전환하지 않는다.

### 병렬 작업과 동시 작업 인터럽트

- 같은 worktree 또는 같은 작업 브랜치에는 동시에 하나의 writer만 허용한다.
- 서로 다른 작업 브랜치와 작업 공간에서는 병렬 구현할 수 있다. 다른 작업자의 worktree를 공유하거나 그 브랜치를 임의로 전환하지 않는다.
- 여러 작업이 같은 파일·API·DB migration·공유 계약을 변경하면 구현 전에 소유 범위, 의존 관계와 PR 통합 순서를 조정한다. 조정되지 않은 중복 변경은 진행하지 않는다.
- PR 병합은 순서대로 수행한다. 선행 PR이나 base 변경으로 영향을 받은 후속 브랜치는 변경을 반영하고 충돌을 해결한 뒤 영향 범위의 검증을 다시 통과해야 한다. 공유 `dev`에서 충돌을 직접 수정하지 않는다.
- 계획 검토, 코드 리뷰와 검증 작업은 파일을 수정하지 않는 조건으로 병렬 실행할 수 있다.
- 충돌하는 작업이 현재 Codex가 명확히 식별하고 제어할 수 있는 agent/thread라면 해당 쓰기 작업을 interrupt하고 새 작업도 중단한다.
- 식별할 수 없는 작업, 사용자의 별도 터미널·IDE 프로세스 또는 외부 자동화는 임의로 종료하거나 interrupt하지 않는다. 이 경우 새 작업만 중단하고 사용자에게 소유권 확인을 요청한다.
- 충돌 감지 시 stash, 임시 commit, reset, checkout, 파일 되돌리기, 자동 병합으로 작업 공간을 정리하지 않는다.
- 중단 보고에는 현재 branch, dirty 파일, 식별된 task/agent, 예상 충돌 범위, 수행하지 않은 mutation과 재개에 필요한 결정을 포함한다.

다음 형식을 사용한다.

```text
[CONCURRENT-WORK-BLOCKED]
branch: <branch>
detected_work: <task, agent, thread, or unknown>
dirty_or_overlap:
  - <file or scope>
action_taken: <interrupted identifiable writer | stopped new task only>
mutations_not_performed:
  - <stash, reset, switch, pull, merge, commit, push, etc.>
resume_condition: <developer decision or existing task completion>
[END-CONCURRENT-WORK-BLOCKED]
```

### 일반 이슈 작업 흐름

1. GitHub Issue와 Obsidian task note를 준비하고 계획 검토를 통과한다.
2. 최신 `origin/dev`에서 작업 브랜치를 만들고 시작 전 점검을 통과한 clean/safely-attributed 작업 공간에서 구현한다.
3. 변경 범위의 테스트와 완료 체크리스트를 실행한다.
4. 관련 이슈를 연결한 commit을 만들고 승인된 원격 작업 브랜치로 push한다. `dev` 대상 PR에 변경 내용, 검증 결과와 관련 이슈를 기록한다.
5. PR head와 base의 최신 상태, 충돌 여부 및 필요한 검증·리뷰를 확인한 뒤 기존 사용자 승인 게이트에 따라 PR을 병합한다. 병합 자체를 배포 승인으로 간주하지 않는다.
6. 원격 `dev`의 병합 결과를 확인하고 task note와 이슈를 종료한다. 브랜치 push 또는 미병합 PR을 `dev 반영 완료`로 보고하지 않는다.
7. `dev`/`main`에 공개된 commit은 rebase, amend 또는 force push로 다시 쓰지 않는다. 다른 작업자가 공유하는 작업 브랜치의 이력도 임의로 재작성하지 않는다. 수정은 새 commit으로 추가하며, 이력 재작성이 필요하면 별도 명시 승인을 받는다.

### Hotfix 흐름

- hotfix 브랜치는 `hotfix/<issue-or-date>-<slug>` 형식으로 만든다.
- 최신 `origin/main`과 동기화된 clean 기준에서 hotfix 브랜치를 만든다. dirty 상태나 분기 상태에서는 시작하지 않는다.
- 필요한 최소 수정과 검증을 완료한 뒤 hotfix PR을 `main`에 병합한다. `main`에 직접 commit/push하지 않는다.
- `main` 병합 후 최신 `origin/dev`에서 `sync/hotfix-<issue-or-date>-to-dev` 브랜치를 만들고, 최신 `origin/main`을 이 sync 브랜치에 merge하여 역동기화한다.
- 충돌은 sync 브랜치에서 해결하고 필요한 검증을 수행한 뒤 `dev` 대상 PR로 병합한다. 충돌이 없어도 `dev`에 직접 merge/push하지 않는다.
- 두 원격 브랜치에 hotfix 변경이 반영된 사실을 확인한다. 역동기화를 임의 cherry-pick, rebase 또는 force push로 대체하지 않는다. 예외가 필요하면 이유와 복구 계획을 제시하고 사용자의 명시적 승인을 받는다.

## 11. Git과 안전

- 기존 dirty worktree와 사용자 변경을 보존한다. 관련 없는 파일을 수정하거나 되돌리지 않는다.
- `git reset --hard`, 광범위 삭제, 강제 push 같은 파괴적 명령은 명시적 승인 없이 실행하지 않는다.
- 사용자가 요청하지 않은 commit, push, PR, 배포를 수행하지 않는다.
- 배포와 운영 환경 변경은 별도 사용자 승인 및 저장소 규칙이 있을 때만 수행한다.
- git 의 커밋 메시지는 '커밋 타입: 타이틀'의 형태로 작성하되 커밋 타입은 영어로, 타이틀은 해당 커밋 작업의 핵심 내용을 한글로 작성한다.

개발 배포 설정의 원본은 GitHub Actions의 `development` Environment다. `dev`는 Git 브랜치 이름으로 사용한다. 운영 배포는 `prod` Environment를 사용한다. 환경별 값을 저장소에 복제하지 않는다.

## 12. API 문서화와 변경 영향 전파

- 공개 HTTP API의 계약 원본은 Controller/HTTP DTO와 Swagger(OpenAPI) annotation이며, 사람과 타 개발팀 AI agent를 위한 저장소 루트 `APIDOC.md`를 함께 유지한다.
- API가 포함된 구현 작업은 완료 범위에 Swagger 문서와 `APIDOC.md` 갱신을 반드시 포함한다. request body/parameter/header/cookie, 정상 response/status/header, 가능한 예외 response/status/error code를 빠짐없이 문서화한다.
- API 추가뿐 아니라 path, method, field, 타입, 필수 여부, enum, status, error code, cookie/header, 인증 방식 또는 redirect가 변경되거나 삭제될 때도 Swagger와 `APIDOC.md`를 같은 작업에서 갱신한다.
- API 변경 전 `rg` 등으로 해당 DTO, use case, 예외, 공통 응답, 호출 endpoint를 사용하는 Controller와 테스트를 검색한다. 직접 수정한 API 외에도 공유 DTO·공통 예외·인증/cookie 정책·상태 전이 변경으로 영향을 받는 모든 API를 확인하고 함께 문서화한다.
- API 변경 작업의 검증에는 변경 endpoint의 Controller/acceptance test와 `/v3/api-docs` 생성 결과 확인을 포함한다. Controller의 공개 endpoint 목록과 `APIDOC.md`의 endpoint 목록이 일치하는지 완료 전에 대조한다.
- Swagger UI와 OpenAPI JSON/YAML의 노출 범위는 보안 정책을 따른다. 운영 노출 정책이 바뀌면 관련 설정, 배포 문서와 `APIDOC.md` 접근 안내를 함께 갱신한다.
