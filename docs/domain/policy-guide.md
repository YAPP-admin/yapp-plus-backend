# 제품 정책의 백엔드 적용

제품 정책과 표준 용어의 원본은 [YAPP+ 제품 정책 저장소](https://github.com/YAPP-admin/yapp-plus-policy)다. 백엔드 문서는 정책 ID로 연결하고 공개 계약·저장 구조·구현 근거를 기록한다. 이 전환에서 대조한 정책은 [`7a19e14a06407b4d0b7dfb937d0286f2f7a38874`](https://github.com/YAPP-admin/yapp-plus-policy/commit/7a19e14a06407b4d0b7dfb937d0286f2f7a38874)다.

## 정책 확인

1. 정책이나 용어가 필요한 작업은 **현재 Git worktree의 루트**에서 시작한다. Linear Workbench **Build → Local Codex**로 새 worktree를 열었으면 그 worktree의 루트 `AGENTS.md`를 적용한다. `.policy/`는 worktree마다 준비한다. [제품 저장소 연동 지침](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#제품-레포에서-사용하기)

   - `.policy/`가 없으면 `git clone https://github.com/YAPP-admin/yapp-plus-policy.git .policy`를 실행한다.
   - 해당 경로에 정책 저장소가 이미 있으면 `git -C .policy pull --ff-only`를 실행한다.
   - 성공하면 `git -C .policy rev-parse HEAD`로 확인한 SHA를 작업 기록에 남긴다. 경로가 정책 Git 저장소가 아니거나 복제·갱신에 실패해 원본을 확인할 수 없으면 사용자에게 원인을 알리고 정책에 의존하는 판단을 보류한다.

2. 로컬 `.policy/README.md`의 [정책 색인](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#읽을-파일)에서 관련 파일을 골라 정책 ID와 반영 상태를 함께 읽는다. 어드민은 해당 기능 정책을 같이 확인한다. 공식 표현은 [용어집](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/glossary.md), 실제 저장 이름과 의미는 [데이터 설계](../../DATA_DESIGN.md#제품-용어와-저장-식별자)에서 찾는다.
3. 설계·테스트·PR에 정책 ID를 인용한다. 사용자에게 노출되는 계약은 [APIDOC](../../APIDOC.md)과 Controller·DTO·OpenAPI를 대조한다. 출결 판정과 점수 계산은 서버가 확정한다. [시스템 설계](../../SYSTEM_DESIGN.md)는 런타임 경계와 실행 근거를 설명한다.

## 정책 차이와 변경 기록

- 구현 차이는 해당 정책 ID, 확인한 정책 SHA, 서버·플랫폼 범위와 코드·테스트 근거를 함께 기록한다. `[미반영]` 항목의 현재 동작은 [공개 계약](../../APIDOC.md#제품-정책과-현행-api의-차이)과 실행 근거를 확인한다. 현재 스키마·API 식별자는 해당 구현이 변경될 때 갱신한다.
- 정책에 없거나 요청과 충돌하는 제품 결정은 구현 전에 확인한다. 정관·운영세칙의 해석이 필요하면 근거 조항과 확정 결정을 Linear에 남긴다. [Linear 작업 흐름](../engineering/linear-workflow.md#미정-결정-확인과-재개)
- 정책 자체의 오류·수정·추가는 근거와 정책 ID를 담은 별도 정책 저장소 PR에서 검토한다. 정책 PR과 백엔드 작업이 모두 필요하면 Linear에서 의존 관계를 기록하고 양쪽 PR을 연결한다. 적용한 정책 SHA와 백엔드 검증 결과를 기록하고 구현을 확인한 뒤 반영 상태를 갱신한다. 남은 서버 또는 클라이언트 작업이 있으면 `[미반영]` 표시를 유지한다. [정책 갱신 절차](https://github.com/YAPP-admin/yapp-plus-policy/blob/main/README.md#갱신)
