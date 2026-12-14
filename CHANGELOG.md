# YAPP Plus 백엔드 운영 패치노트

## 2.0.0

2026-12-11(KST) · 운영 커밋 `d016749dd62a4847815fdec8fa6859bc3f2baa0e` · [운영 배포](https://github.com/YAPP-admin/yapp-plus-backend/actions/runs/48795295560)

[릴리스 PR #282](https://github.com/YAPP-admin/yapp-plus-backend/pull/282) · [클라이언트 사전 패치노트](https://discord.com/channels/1017275030180212916/1580938742749728862) · [배포 커밋의 API 계약](https://github.com/YAPP-admin/yapp-plus-backend/blob/d016749dd62a4847815fdec8fa6859bc3f2baa0e/APIDOC.md)

### 앱

- **호환성 변경** `GET /api/attendance-history`의 `items[].attendanceStatus`를 `items[].attendanceDetails` 배열로 교체했습니다. iOS·AOS는 상세 출결 값과 지각·조퇴 조합을 처리해야 합니다.
- **호환성 변경** 정산 후보를 승인된 미탈퇴 회원으로 확대했습니다. iOS·AOS는 미초대 후보의 `recipientId: null`을 처리하고, 해당 후보를 포함해 정산을 생성하거나 수정할 때 후보의 `userId`를 `recipientUserIds`로 보내야 합니다.
- 승인된 사용자가 `GET /api/generations`로 전체 기수 목록을 조회할 수 있습니다. `GET /api/app-versions/minimum`은 플랫폼별 최소 지원 빌드를 반환하며, 배포 초기값은 iOS·AOS 모두 `0`입니다.
- 본인 프로필에 소속 팀 정보가 추가됐습니다. 정산 상세에서는 송금 대상자가 본인의 상태 변경 시각을 조회할 수 있습니다. 팀 사진 승인으로 출결이 인정된 참석자에게는 알림이 발송됩니다.

### 어드민

- 뒤풀이 목록의 예정·지난 분류 기준을 시작 시각에서 투표 마감 시각으로 변경했습니다.

## 1.0.0

2026-12-07(KST) · 운영 커밋 `79b00685a9d47337cd3d52ea36e724021480afd3` · [배포 #102](https://github.com/YAPP-admin/yapp-plus-backend/actions/runs/47818590602)

| 릴리스 | 기준 | 앱 개발자에게 전달할 변경 |
| --- | --- | --- |
| **초기 기준** `1.0.0` | 운영 API 계약의 첫 기준 등록 | 기존 `/api/...` 호출을 v1 계약으로 유지합니다. `GET /api/generations/current/sessions`의 세션 항목에는 `endDate`가 내려갑니다. 당일 일정은 `date`와 같은 값입니다. |

[운영 v1 계약](docs/api/baselines/v1.0.0.openapi.json)
