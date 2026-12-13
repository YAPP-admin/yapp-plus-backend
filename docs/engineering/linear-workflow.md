# Linear 이슈와 GitHub PR 작업 흐름

[AGENTS.md](../../AGENTS.md)의 브랜치, 검토, 배포 규칙을 적용한다.

## 작업 접수

- 새 백로그와 작업은 Linear에서 관리한다. 이슈에 목표, 수용 기준, 작업 범위, 영향받는 클라이언트나 관련 이슈를 기록한다.
- 진행 중인 기존 GitHub 이슈를 이관할 때는 해당 Linear 이슈와 기존 PR을 연결한다. GitHub에 남은 완료 이력은 보관한다.
- 범위가 명확한 변경은 하나의 이슈로 처리한다. 제품 정책 결정과 구현의 담당 또는 시점이 다르면 상위·하위 이슈로 나눈다.

## 단일 시작 명령

YAPP Plus 백엔드 프로젝트의 **로컬 Codex**에 `Linear 작업 시작`을 입력한다. 특정 이슈를 지정할 때는 같은 명령에 ID 또는 이슈 링크를 덧붙인다. 예시는 `Linear 작업 시작 YAPP-123`이며 실제 키는 Linear에서 조회한다.

1. Linear MCP에서 로그인 사용자와 대상 프로젝트를 확인한다. 대상은 `YAPP-admin/yapp-plus-backend`에 연결된 YAPP Plus 백엔드 작업이다. 프로젝트를 한 곳으로 확인할 근거가 부족하면 프로젝트 링크를 요청한다.
2. ID 없이 시작하면 내게 배정된 진행 중 이슈 가운데 이 저장소 작업이며 진행 중인 Codex 작업이나 열린 PR이 있는 항목을 우선 재개한다. 신규 작업은 내게 배정됐고 팀 워크플로에서 구현을 시작할 수 있는 상태이며, 수용 기준이 명확하고 차단 의존성이 없는 이슈 중 우선순위가 높은 한 건을 고른다. 우선순위가 같으면 먼저 생성된 이슈를 고른다. 이슈가 없으면 그 상태를 보고한다. 다른 담당자의 작업을 대신 시작하는 경우에는 사용자의 지시를 확인한다.
3. 같은 이슈에 활성 작업이나 열린 PR이 있으면 중복 브랜치 및 PR을 만들지 않는다. 다른 작업자가 소유한 작업은 상태와 링크를 알려 작업 충돌을 피한다.
4. 선택한 이슈, 근거와 검증 범위를 알린 뒤 구현한다. 이 명령의 완료 범위는 검증한 변경의 작업 브랜치 push와 `dev` 대상 초안 PR 생성까지다. 계획 확인이 필요할 때는 아래 규칙을 적용한다.

## 최초 연결

개인 Mac에서 공식 Linear MCP를 등록하고 브라우저에서 OAuth를 승인한다. 등록 후 다음 로컬 Codex 세션에서 이슈를 읽을 수 있는지 확인한다.

```sh
codex mcp add linear --url https://mcp.linear.app/mcp
```

GitHub의 기존 로컬 인증으로 PR을 발행한다. Linear의 GitHub 연동은 해당 저장소의 PR 연결과 상태 표시 용도로 사용한다. GitHub 이슈 동기화는 채택한 백로그 흐름에 필요하지 않다. OAuth 정보와 비밀값은 로컬 인증 저장소에서 관리한다. [Linear MCP](https://linear.app/docs/mcp) · [Linear GitHub 통합](https://linear.app/docs/github)

## 추가 결정

- Codex는 구현 전에 이슈 본문, 결정이 기록된 댓글, 연결된 계약과 관련 코드를 확인한다. 정책, 사용자 동작, 공개 API, 권한, 데이터 보존 또는 출시 범위가 미정이면 Linear 이슈의 에이전트 활동에서 **결정할 질문, 선택지, 각 선택의 영향과 권장안**을 남기고 답변을 기다린다. Linear에 질문을 남길 수 없는 실행에서는 현재 대화로 질문하고 이슈 ID를 함께 기록한다.
- 미확정 결정에 의존하는 코드 작성, 커밋과 PR 발행은 보류한다. 코드 조사, 기존 계약 확인, 선택지 비교는 진행할 수 있다. 구현 내부에서 되돌리기 쉬운 선택은 수용 기준을 유지하는 범위에서 진행하고 PR에 근거를 남긴다.
- 이슈 담당자의 결정이 확인되면 수용 기준 또는 결정 댓글을 갱신하고, 해당 이슈와 브랜치에서 재개한다. 기존 초안 PR이 있다면 갱신한다. 권장안이나 응답 대기 시간은 승인 근거로 사용하지 않는다.

예시 질문

> 현재 앱은 `attendanceStatus`를 읽습니다. v1에 기존 필드를 유지하면서 새 필드를 추가할지, v2에서 새 응답을 제공할지 선택해 주세요. 운영 중인 앱에는 첫 번째가 호환되고, 두 번째는 앱에서 새 경로를 호출해야 합니다.

## 브랜치와 상태

1. 최신 `origin/dev`에서 `codex/<LINEAR-ID>-<slug>`로 분기한다. 기존 이슈 브랜치와 열린 PR을 먼저 확인한다.
2. 검증한 뒤 `dev` 대상 초안 PR 제목에 `[<LINEAR-ID>]`를 붙이고, 본문에 Linear 이슈 링크, 변경 범위, 테스트, API 호환성, 클라이언트 후속 작업을 적는다. GitHub 연동으로 이슈에 PR 첨부가 생겼는지 확인한다. 자동 연결이 아직 구성되지 않았다면 해당 Linear 이슈에 PR 링크를 한 번 남긴다.
3. 결정 대기는 이슈에 질문을 남긴다. 구현 및 필수 검증을 마치고 `dev` 대상 PR을 생성하거나 갱신하면 Linear 상태를 정확히 `In Review`로 변경한다. 초안 PR도 검증이 끝났으면 포함한다. 이미 같은 상태라면 유지한다. 종료 전에 Linear 상태와 PR 링크를 확인하고 보고한다. 모든 필수 구현 PR의 `dev` 병합과 수용 기준 충족은 개발 완료다. 운영 적용은 별도로 성공한 배포의 링크, 버전과 SHA를 기록한다.
4. GitHub 연동의 상태 전환 범위를 `dev` 대상 작업 PR에 맞춘다. 릴리스 PR이나 다른 저장소 PR의 병합으로 미완료 이슈를 닫지 않는다.

로컬 Codex의 기본 권한은 대상 저장소의 작업 브랜치 쓰기와 초안 PR 생성에 한정한다. 병합, 운영 배포 및 운영 데이터·비밀 접근은 현행 승인 경로를 사용한다.

## YAP-109 릴리스 명령

릴리스 담당자는 [YAP-109](https://linear.app/yappplus/issue/YAP-109/backend-릴리스용-이슈)에 아래 형식 중 하나로 최상위 댓글을 남기고 Linear의 **Build → Local Codex**를 실행한다. 평소 작업 접수 규칙과 별개로 아래 릴리스 명령을 수행한다. 한 번의 Build에서 담당자가 지정한 댓글 한 건을 처리한다. 대상이 명시되지 않았으면 Linear MCP로 조회한 최상위 댓글 중 담당자의 가장 최근 릴리스 명령을 사용한다.

```text
패치노트 게시 https://github.com/YAPP-admin/yapp-plus-backend/pull/<번호>
운영 반영 확인 vX.Y.Z https://github.com/YAPP-admin/yapp-plus-backend/actions/runs/<실행-ID>
```

1. Codex는 YAP-109에서 원문과 댓글 UUID를 확인해 `LINEAR_COMMENT_ID`에 넣고 다음 명령을 실행한다. Actions에서 실행 결과를 확인하고 YAP-109의 게시 또는 운영 확인 결과 링크를 보고한다. 이 명령은 GitHub의 `Deploy` 실행이나 릴리스 PR 병합을 수행하지 않는다.

   ```sh
   gh workflow run linear-patchnotes.yml --repo YAPP-admin/yapp-plus-backend --ref main -f linear_comment_id="$LINEAR_COMMENT_ID"
   ```

2. **패치노트 게시**는 같은 저장소의 `dev → main` PR과 해당 PR head의 성공한 개발 Deploy를 확인한다. 직전 Discord 패치노트의 마지막 후보 SHA부터 현재 PR head까지 변경을 비교한다. [YAP-53](https://linear.app/yappplus/issue/YAP-53/운영-배포-전략-api-버저닝-강제-업데이트-배포-타이밍)의 기준으로 가장 높은 영향 등급을 적용해 버전을 계산한다. [Discord 패치노트 채널](https://discord.com/channels/1017275030180212916/1580237323420045422)의 상위 메시지는 `패치노트 vX.Y.Z` 한 줄이다. 스레드에는 앱과 어드민을 H2로, 메이저·마이너·패치 사항을 H3로 나누고 각 항목에 Linear와 PR 링크를 붙인다. CI, 테스트, 운영 설정 등 클라이언트 영향이 없는 항목은 목록에서 제외한다.
3. **운영 반영 확인**은 `main`의 `Deploy`와 `deploy-operating` 작업이 모두 성공했는지 확인한다. 같은 버전의 사전 공지에 고정한 후보와 실제 배포의 Git 트리가 일치하면 Discord 스레드에 운영 SHA와 Deploy 링크를 기록한다. 게시에 포함된 완료 대상 중 Linear 상태가 `In Review`인 이슈를 `Done`으로 바꾼다. 배포 진행 중이면 끝난 뒤 같은 댓글로 다시 Build할 수 있다. 배포 실패나 변경 불일치는 기록하고 상태를 유지한다.
4. 다시 실행하면 기존 결과를 사용한다. 이미 시작한 게시의 PR head와 변경 요약을 고정하며, 변경된 후보나 실패 사유는 Linear 결과에서 확인한다. 형식을 고치거나 새 Deploy를 확인할 때는 새 댓글을 남긴다.

### 작업 PR에 남기는 릴리스 정보

클라이언트 영향이 있는 dev 작업 PR의 본문에 다음 `patchnote` 블록을 남긴다. 필요한 화면/API, 응답 차이와 클라이언트 조치를 한 줄로 요약한다. `issues`는 표시할 Linear 이슈, `done`은 이 변경이 운영에 반영되면 전체 수용 기준을 마치는 이슈다. 여러 PR이 필요한 이슈는 필수 변경이 모두 포함되는 마지막 PR에서만 `done`을 지정한다. 서버 내부 변경은 같은 블록에 `[]`를 기록한다. 분류가 필요한 PR에 블록이 빠지면 게시가 멈추고 PR 번호가 YAP-109에 남는다.

````markdown
```patchnote
[
  {
    "surface": "app",
    "level": "minor",
    "summary": "GET /api/generations로 승인된 앱 사용자가 기수 목록을 조회할 수 있어요.",
    "issues": ["YAP-62"],
    "done": ["YAP-62"]
  }
]
```
````

`surface`에는 `app` 또는 `admin`, `level`에는 `major`, `minor`, `patch`를 쓴다. 한 PR에서 양쪽 계약이 바뀌면 각각 항목을 기록한다.

### 최초 활성화

- GitHub 저장소에 `main` 브랜치만 허용하는 `release-notes` Environment를 만들고, Environment Secrets에 YAPP Linear 이슈를 읽고 댓글과 상태를 수정할 수 있는 자동화 계정의 `LINEAR_API_KEY`, 패치노트 채널을 읽고 메시지와 공개 스레드를 작성할 수 있는 Discord 앱의 `DISCORD_BOT_TOKEN`을 등록한다.
- `release-notes` Environment Variables에 `LINEAR_RELEASE_AUTHOR_IDS`를 등록한다. 승인된 릴리스 댓글 작성자의 Linear UUID를 공백으로 구분해서 입력한다.
- 자동화 도입 전 패치노트에 후보 SHA가 현재 형식으로 기록돼 있지 않다면, 직전 버전과 마지막 SHA를 확인해 `PATCHNOTES_BASELINE_VERSION` 및 `PATCHNOTES_BASELINE_SHA`로 지정한다. 버전은 `v` 없이 기록한다.
- 워크플로가 `main`에 반영되고 토큰과 변수가 준비되면 YAP-109에서 Build로 실행한다. 두 명령의 운영 권한은 릴리스 담당자의 댓글로 확인하고 GitHub 워크플로에서 작성자를 다시 확인한다.
