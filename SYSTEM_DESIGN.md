# 시스템 설계

- 모듈·의존성·예외 규칙은 [AGENTS.md](AGENTS.md) 참고
- 외부 계약과 저장 구조는 [APIDOC.md](APIDOC.md), [DATA_DESIGN.md](DATA_DESIGN.md) 참고
- 제품 동작과 용어는 [YAPP+ 제품 정책 색인](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#읽을-파일), 백엔드 적용은 [정책 가이드](docs/domain/policy-guide.md) 참고

## 모듈과 실행 경계

| 모듈 | 책임 | 프로젝트 의존성 |
| --- | --- | --- |
| 루트 | Gradle 집계, 플러그인·JVM 및 공통 테스트 정책 | 집계만 담당 |
| `api` | Spring Boot·Lambda 진입점과 Spring 조립, HTTP 요청·응답, 인증 필터, 오류 매핑 | `implementation(application)`, `runtimeOnly(infra)` |
| `application` | 업무 유스케이스, 입력·출력 port, 트랜잭션 사용 계약 | `api(domain)` |
| `domain` | 모델, 값 객체, 정책과 불변식 | 내부 모듈 의존성 없음 |
| `infra` | JDBC/JPA·Flyway, 외부 연동·암호화·저장·발송 어댑터 | `implementation(application)`, `implementation(domain)` |

- 요청 흐름은 HTTP 필터 → Controller → 유스케이스 → port → 어댑터 순서
- Spring 런타임 조립은 `backend.yappplus` 패키지에서 port와 어댑터를 연결
- PostgreSQL·외부 연동 오류는 어댑터에서 변환하고, API는 도메인·유스케이스 오류를 HTTP 응답으로 매핑

| 실행·검증 방식 | 진입점·산출물 | Gradle 작업 |
| --- | --- | --- |
| 로컬·테스트 | Spring Boot, Boot 실행 JAR | `:api:bootJar` |
| 배포 | API Gateway HTTP API → Java 21 Lambda → Spring MVC. 클래스와 `lib/` 의존성을 담은 ZIP 사용 | `:api:lambdaZip`, `:api:verifyLambdaZip` |

근거는 [Gradle 설정](settings.gradle.kts), [API 빌드](api/build.gradle.kts), [Spring 설정](api/src/main/resources/application.yaml)이다.

어드민 소모임 대표 이미지는 소모임 사진 버킷의 `gathering/thumbnails/`에 5분 유효 PUT URL을 발급한다. 공지 이미지와 동일한 필드로 요청하고, 성공한 업로드의 키를 생성·수정 요청에 전달한다. 기존 소모임 인증 글 예약과 별개이며 서버는 대표 이미지 발급 시 별도 예약 행을 저장하지 않는다.

소모임 인증 글 상세는 승인과 글 열람 범위를 확인한 뒤 저장된 사진 객체 키로 5분 유효 S3 읽기 URL을 서명한다. `GATHERING_PHOTO_BUCKET`이 지정되면 해당 버킷을 사용하고, 기본 연결은 배포 환경의 공용 비공개 이미지 버킷 `POST_IMAGE_BUCKET`이다. 리전은 `GATHERING_PHOTO_REGION`, `AWS_REGION`, `ap-northeast-2` 순서로 적용한다. 소모임 인증 글 수정 사진도 같은 버킷을 사용한다. 서버는 `gathering-post-uploads/` 하위에 5분 유효 쓰기 URL을 서명하며 앱은 응답의 서명된 헤더를 보낸다. 쓰기 URL의 `If-None-Match: *`는 같은 키에 대한 재업로드를 방지한다. 실행 역할은 사진 객체 읽기와 쓰기 권한을 사용한다. 전용 버킷을 지정해도 같은 객체 권한이 필요하다. 업로드의 S3 메타데이터 조회가 403 또는 404이면 요청에서 사용할 수 없는 사진으로 처리한다. 사진에 대해서는 저장 형식·크기·체크섬·파일 시그니처를 확인하고 글과 예약 상태를 한 DB 트랜잭션에서 반영한다. 미사용 업로드의 자동 정리는 별도 작업이다.

어드민 소모임 목록은 원본 참조를 유지하고 같은 읽기 URL 발급기를 통해 표시용 `thumbnailUrl`을 반환한다. 표시할 수 없으면 null이다.

앱 소모임 목록과 참여자 조회는 승인 확인 후 대표 이미지의 기존 `gathering/` 객체 키를 같은 비공개 버킷의 5분 읽기 URL로 서명한다. 공개 HTTPS URL은 그대로 반환하며, 지원하지 않는 참조나 서명 실패는 기본 이미지 표시용 빈 문자열로 처리한다.

소모임의 도메인 경계와 미정인 제품 결정은 [소모임 도메인 설계](docs/domain/gathering.md)에 기록한다.

앱의 활동 기록 조회는 `GatheringActivityQuery`에서 가입 승인을 확인하고 PostgreSQL 어댑터의 읽기 전용 반복 읽기 트랜잭션으로 상태·주차 완료·인증 글 페이지를 조회한다.

앱 번개 대표 사진은 소모임 사진과 같은 비공개 S3 버킷의 `impromptu/thumbnails/`에 저장한다. 기존 S3 이미지 어댑터로 5분짜리 덮어쓰기 방지 PUT URL을 발급하고, 앱 번개 생성 시 파일의 메타데이터와 시그니처를 검증한다. 사진 예약은 발급 회원에게 귀속되며 1시간 이내에 한 번 사용한다. 미사용 예약과 객체의 자동 정리는 별도 작업이다.

앱 번개 기록 사진은 같은 S3 버킷의 `impromptu/records/`에 저장하며 동일한 PUT 서명 및 사진 검증 어댑터를 사용한다. 기록 사진 예약은 작성자와 대상 번개에 귀속된다. S3 검증을 끝낸 뒤 DB 트랜잭션에서 번개 공개 상태와 현재 참여를 다시 확인하고, 검증한 사진 예약을 기록 저장과 함께 소비한다. [COM-04·MEM-05](https://github.com/YAPP-admin/yapp-plus-policy/commit/c84b7c8e3f5d2a63dbf75ce3981b0beea52e9009)


번개 수정은 사진 교체 시 같은 검증을 사용한다. S3 검증은 DB 잠금 전에 수행하고 저장 트랜잭션에서 사진 예약과 모집 상태를 재검사한다. 일정 변경 알림은 기존 알림 작업과 알림함을 사용하며, 저장 커밋 이후 기존 푸시 워커가 발송한다.

## 저장소와 외부 연동

| 경계 | 서비스 | 역할·운영 기준 |
| --- | --- | --- |
| 관계형 데이터 | Supabase PostgreSQL | infra가 JDBC/JPA 저장 접근과 트랜잭션 구현. 별도 배포 작업에서 Flyway 적용·검증. Lambda 시작 시 Flyway 비활성 |
| 인증 | Kakao·Google·Apple OIDC | 제공자별 로그인 검증. Apple 서버 통지·자격 증명 처리, 자격 폐기는 outbox로 처리. 앱과 Staff 인증 분리 |
| 객체 저장 | 비공개 버전 관리 S3 | 공지 이미지·팀 출석 사진·정산 첨부 저장. 업로드 등 접근에 서명 URL 사용. 팀 사진 조회는 저장된 객체 버전을 참조 |
| 암호화 | KMS 연동 | 계좌 정보와 푸시 기기 정보의 암호화 경계 |
| 푸시 | FCM, PostgreSQL | 워커가 발송. DB에 수신·배달·재시도·푸시 payload 스냅샷 보관. Scheduler·SQS/DLQ 구성은 환경별 활성화 조건 적용 |
| 관측 | CloudWatch | 로그와 경보로 워커, 대기열, 이미지 정리 상태 관측. API Gateway 접근 로그로 [API별 응답 시간 조회](infrastructure/aws/README.md#api-응답-시간-조회) |

| 예약 작업 | 실행 방식 |
| --- | --- |
| 팀 사진 정리와 출결 자동 마감 | EventBridge Scheduler → 팀 사진 정리 Lambda. 만료된 사진 객체 버전·삭제 마커 정리, 같은 Lambda에서 출결 자동 마감 수행 |
| 공지 이미지 삭제 | EventBridge Scheduler → 공지 이미지 삭제 Lambda |
| 푸시 발송 | EventBridge Scheduler → 알림 발송 Lambda |
| Apple 자격 폐기 | EventBridge Scheduler → Apple 폐기 Lambda |

- 팀 사진의 파일 보관·정리와 운영진의 출석 심사는 별개다. 심사 대기 기록이 남은 팀 세션은 마감되지 않으며, 마지막 심사 후 예약 작업의 다음 주기에 마감을 처리한다. 수동·예약 마감은 같은 트랜잭션 처리로 출결과 점수를 확정한다. 예약 대상의 종료 시각은 `attendance_auto_close_activation`과 같거나 이후여야 한다. [출석 마감 구현](infra/src/main/kotlin/backend/yappplus/attendance/persistence/PostgresAdminAttendanceAdapter.kt) · [`ATT-06` 현행 차이](APIDOC.md#제품-정책과-현행-api의-차이)
- 앱 탈퇴는 트랜잭션에서 세션과 알림 기기를 폐기하며 Apple 자격 폐기는 outbox 작업으로 예약한다. 앱 계정과 저장된 소속의 처리 범위는 [앱 탈퇴 계약](APIDOC.md#12-앱-탈퇴)에 따른다. [저장 어댑터](infra/src/main/kotlin/backend/yappplus/user/persistence/JdbcUserWithdrawalAdapter.kt)

구성 근거는 [AWS 애플리케이션 템플릿](infrastructure/aws/template.yaml), [AWS 운영 절차](infrastructure/aws/README.md), [DB 공통 설정](infra/src/main/resources/application-db.yml)이다.

## GitHub Actions와 배포

### 전환된 환경 매핑

| 항목 | 개발 | 운영자 경로 |
| --- | --- | --- |
| Git 브랜치 | `dev` | `main` |
| GitHub Environment | `development` | `prod` |
| 물리 리소스 계열 (`Environment`) | 기존 `prod` | 기존 `dev` |
| 런타임 (`DeploymentEnvironment`) | `dev` | `prod` |
| DB·브라우저 설정 | 개발 DB·개발 브라우저 설정 | 서울 리전 운영 DB·운영 브라우저 설정. 마이그레이션은 별도 Flyway 자격 사용 |
| 대상 검증 | [개발 배포 스크립트](scripts/aws/deploy_switched_development.sh) | [운영 배포 스크립트](scripts/aws/deploy_operating_release.sh) |

- 위 매핑은 워크플로와 스크립트가 검증하는 전환 구성
- 논리·물리 이름이 같던 초기 구성과 기록은 [AWS 운영 절차](infrastructure/aws/README.md) 참고
- 실제 GitHub 변수·AWS 리소스·배포 성공 여부는 대상 환경과 실행 기록에서 확인

### 실행 경로

| 경로 | 실행 조건 | 작업 순서 |
| --- | --- | --- |
| 개발 | `dev` 배포 | 빌드·infra 테스트 → 아티팩트 발행 → `migrate-dev` → `deploy-development` |
| 운영 아티팩트 준비 | `operator` 모드의 `main` push | 빌드·infra 테스트 → 아티팩트 발행 |
| 운영 적용 | `operator` 모드의 `main` 수동 실행 | 빌드·infra 테스트 → 아티팩트 발행 → `migrate-operating` → `deploy-operating` |
| 기존 운영 경로 | 운영 모드 미설정 또는 `legacy` | `preflight-prod` → `migrate-prod` → `deploy-prod` |

- [CI](.github/workflows/ci.yml): API·단위 테스트, [infra 테스트](.github/workflows/infra-tests.yml), 패키징 결과 검사
- [Deploy](.github/workflows/deploy.yml): 환경별 실행 직렬화, 동일 아티팩트의 정확한 버전과 SHA-256 검증
- 배포 권한: GitHub OIDC 역할과 CloudFormation 실행 권한을 환경별로 분리. 초기 역할과 아티팩트 버킷은 [bootstrap](infrastructure/aws/bootstrap.yaml)에서 정의
- 개발 변경 세트: 허용되는 Lambda 버전 교체를 제외한 리소스 교체·삭제를 거절. 배포 후 API·CORS와 SnapStart 복구 후 DB 동작 검증
- [SAM/CloudFormation 템플릿](infrastructure/aws/template.yaml): API·Lambda 버전과 `live` alias, 로그, 작업 스케줄, 스토리지 정의. 배포 revision으로 동일 ZIP의 설정 변경도 새 버전으로 반영
- API SnapStart: 템플릿의 환경별 조건에 따라 적용
