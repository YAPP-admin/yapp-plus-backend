# 제품 정책의 백엔드 적용

이 문서는 공식 정책을 확인하고 백엔드에 적용하는 공통 절차다. 제품 정책과 표준 용어의 원본은 [YAPP+ 제품 정책 저장소](https://github.com/YAPP-admin/yapp-plus-policy)다. 백엔드 문서에서는 정책 ID와 원문 링크로 해당 정책을 찾아갈 수 있게 한다.

## 정책 확인

1. 정책이나 용어가 필요한 작업은 **현재 Git worktree의 루트**에서 시작한다. Linear Workbench **Build → Local Codex**로 새 worktree를 열었으면 그 worktree의 루트 `AGENTS.md`를 적용한다. `.policy/`는 worktree마다 준비한다. [제품 저장소 연동 지침](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#제품-레포에서-사용하기)

   - `.policy/`가 없으면 `git clone https://github.com/YAPP-admin/yapp-plus-policy.git .policy`를 실행한다.
   - 해당 경로에 정책 저장소가 이미 있으면 `git -C .policy pull --ff-only`를 실행한다.
   - 성공하면 `git -C .policy rev-parse HEAD`로 확인한 SHA를 이번 작업에서 읽은 원문의 추적 기록으로 남긴다. 정책 확인의 기준은 작업 시작 시 갱신한 공식 원문이다. 경로가 정책 Git 저장소가 아니거나 복제·갱신에 실패해 원본을 확인할 수 없으면 사용자에게 원인을 알리고 정책에 의존하는 판단을 보류한다.

2. 로컬 `.policy/README.md`의 [정책 색인](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#읽을-파일)에서 관련 문서를 골라 본문, 정책 ID, 서버·플랫폼별 반영 상태를 확인한다. 제품 정책, 권한과 기능 규칙은 이 공식 문서에서 확인하고, 제품 용어는 [용어집](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/glossary.md)을 따른다. 어드민은 `admin.md`와 해당 기능 정책을 함께 읽는다.
3. 설계·테스트·PR에 정책 ID를 인용한다. 현재 서버의 HTTP 계약은 [APIDOC](../../APIDOC.md)과 Controller·HTTP DTO·OpenAPI, 저장 제약과 식별자는 [데이터 설계](../../DATA_DESIGN.md)와 Flyway, 런타임 경계는 [시스템 설계](../../SYSTEM_DESIGN.md)에서 확인한다.

## 정책 차이와 변경 기록

- 구현 차이는 해당 정책 ID, 확인한 정책 SHA, 서버·플랫폼 범위와 코드·테스트 근거를 함께 기록한다. `[미반영]` 항목의 현재 동작은 [공개 계약](../../APIDOC.md#제품-정책과-현행-api의-차이)과 실행 근거를 확인한다. 현재 스키마·API 식별자는 해당 구현이 변경될 때 갱신한다.
- 제품 정책의 미정 결정, 변경안, 요청과 공식 정책의 충돌은 구현 전에 Linear에서 결정권자와 확인한다. 정관·운영세칙을 해석하는 경우 근거 조항도 함께 기록한다. 변경안과 승인 전 검토 내용은 Linear에서 다루고, 백엔드 문서에는 공식 정책 ID와 원문 링크, 실제 구현 차이와 근거를 남긴다. [Linear 작업 흐름](../engineering/linear-workflow.md#미정-결정-확인과-재개)
- Linear에서 확정한 정책 수정·추가는 근거와 정책 ID를 담아 정책 저장소 PR로 반영한다. 백엔드 작업도 필요하면 Linear에 의존 관계를 기록하고 양쪽 PR을 연결한다. 적용한 정책 SHA와 검증 결과를 기록하고 구현이 확인되면 공식 정책의 반영 상태를 갱신한다. [정책 갱신 절차](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#갱신)

## 기능별 설계 문서

- 기존 소유 문서에서 계약·스키마·런타임 정보를 먼저 찾고 갱신한다. 해당 기능의 후속 API·DB 작업에서 재사용할 구현 결정이 있고 기존 소유 문서에서 찾기 어려울 때만 관련 기능의 설계 문서를 유지한다.
- 기능별 설계 문서는 모델·계층 간 책임, 상태 계산과 저장·조회 경계, 결정 근거를 담는다. 예를 들어 주차를 계산하는 모델이나 마지막 인증 글을 삭제한 뒤 저장값과 조회 상태를 계산하는 책임을 설명하고, 현재 코드·테스트에 연결한다. 외부 API와 물리 스키마의 사실은 Controller·HTTP DTO·OpenAPI와 Flyway에 연결한다.
- 관련 기능의 후속 API·DB 구현·수정에서만 필요한 설계 문서를 읽는다. Build 시작과 정책 해석은 공식 정책 확인 절차를 따르며, 기능별 설계 문서는 정책 결정이나 최신 정책 확인의 근거로 사용하지 않는다. 공통 정책의 사본, 정책 변경안 초안, 승인 전 제품 결정의 보관은 기능별 설계 문서의 범위에서 제외한다.
