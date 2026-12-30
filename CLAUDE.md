@AGENTS.md

## Claude Code 적용

작업 규칙의 원본은 위에서 불러온 `AGENTS.md`다. Claude Code에서는 다음 항목만 바꿔 적용한다.

- 작업 브랜치 이름은 `codex/<LINEAR-ID>-<slug>` 대신 `claude/<이슈 번호>-<slug>`를 사용한다.
- `Codex agent/thread`는 Claude Code 세션과 서브에이전트로 읽는다. 동시 작업 확인과 중단 규칙은 Codex 작업에도 그대로 적용한다.
