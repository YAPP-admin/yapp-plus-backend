# YAPP Plus 백엔드 운영 패치노트

## 1.0.0

2026-12-07(KST) · 운영 커밋 `79b00685a9d47337cd3d52ea36e724021480afd3` · [배포 #102](https://github.com/YAPP-admin/yapp-plus-backend/actions/runs/47818590602)

| 릴리스 | 기준 | 앱 개발자에게 전달할 변경 |
| --- | --- | --- |
| **초기 기준** `1.0.0` | 운영 API 계약의 첫 기준 등록 | 기존 `/api/...` 호출을 v1 계약으로 유지합니다. `GET /api/generations/current/sessions`의 세션 항목에는 `endDate`가 내려갑니다. 당일 일정은 `date`와 같은 값입니다. |

[운영 v1 계약](docs/api/baselines/v1.0.0.openapi.json)
