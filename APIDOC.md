# YAPP Plus API 문서

이 문서는 클라이언트 개발자와 AI agent가 YAPP Plus Backend의 공개 HTTP 계약을 빠르게 파악하기 위한 저장소 문서다. 실행 중인 애플리케이션의 기계 판독 가능한 계약은 OpenAPI JSON/YAML이며, 대화형 문서는 Swagger UI에서 확인한다.

## 문서 접근 경로

| 문서 | 경로 |
| --- | --- |
| Swagger UI | `/swagger-ui.html` |
| OpenAPI JSON | `/v3/api-docs` |
| OpenAPI YAML | `/v3/api-docs.yaml` |

- API base path: `/api`
- Content-Type: 별도 표기가 없으면 `application/json`
- 현재 API version 표기: `v1`
- Springdoc은 `/api/**`만 공개 API 문서 대상으로 수집한다.
- 운영 환경에서 Swagger/OpenAPI endpoint를 외부에 노출할지는 별도 보안·배포 정책으로 결정한다.

## 계약 원칙

- Controller와 HTTP DTO 및 Swagger annotation이 실행 계약의 원본이다.
- 이 파일은 사람이 읽는 설명과 타 개발팀 AI agent용 색인이다.
- API path, method, request/response field, 필수 여부, enum, status, error code, cookie/header, 인증 또는 redirect가 바뀌면 Swagger와 이 파일을 같은 작업에서 수정한다.
- 공유 DTO, 공통 오류, OIDC 상태, cookie 또는 session 정책 변경이 다른 API에 미치는 영향도 함께 확인한다.
- 예시의 `<...>` 값은 실제 credential이 아닌 placeholder다.

## 공통 응답 모델

### AuthenticationResponse

인증 결과는 `result`로 구분한다.

#### 기존 User 로그인 또는 가입 완료

```json
{
  "result": "SIGNED_IN",
  "user": {
    "id": 1,
    "name": "홍길동",
    "phoneNumber": "+821012345678"
  },
  "session": {
    "accessToken": "<access-token>",
    "refreshToken": "<refresh-token>",
    "expiresIn": 3600
  },
  "registrationToken": null,
  "expiresIn": null
}
```

- Native 응답은 `session.refreshToken`을 body에 포함한다.
- Web cookie 흐름은 refresh token을 HttpOnly cookie로 전달하며 `session.refreshToken`을 `null`로 응답한다.

#### 신규 User로 가입 필요

```json
{
  "result": "SIGNUP_REQUIRED",
  "user": null,
  "session": null,
  "registrationToken": "<registration-token>",
  "expiresIn": 600
}
```

- Native 응답은 `registrationToken`을 body에 포함한다.
- Web callback은 registration token을 HttpOnly cookie로 전달한 뒤 프론트엔드로 redirect한다.
- registration token은 일회용이며 만료 시간이 있다.

### ErrorResponse

```json
{
  "code": "AUTHENTICATION_STATE_INVALID",
  "message": "Authentication state is invalid or expired."
}
```

클라이언트는 `message` 문자열이 아니라 `code`로 분기한다.

| HTTP status | code | 의미 |
| --- | --- | --- |
| `400 Bad Request` | `INVALID_REQUEST` | JSON, parameter, enum 또는 전화번호 형식 등 요청 값이 올바르지 않음 |
| `401 Unauthorized` | `AUTHENTICATION_FAILED` | Provider credential, nonce 또는 필수 인증 토큰 검증 실패 |
| `401 Unauthorized` | `AUTHENTICATION_STATE_INVALID` | state, handoff, registration token 또는 refresh token이 만료·폐기·소비됨 |
| `409 Conflict` | `USER_ALREADY_EXISTS` | 동일 OIDC identity 또는 전화번호를 가진 User가 이미 존재함 |

## Cookie 계약

기본 cookie 이름은 환경 설정으로 변경될 수 있다.

| 용도 | 기본 이름 | 속성 |
| --- | --- | --- |
| Web refresh token | `yapp_refresh_token` | `HttpOnly`, `Path=/`, 환경별 `Secure`, 기본 `SameSite=LAX`, refresh TTL |
| Web registration token | `yapp_registration_token` | `HttpOnly`, `Path=/`, 환경별 `Secure`, 기본 `SameSite=LAX`, registration TTL |

- Web 가입 완료 시 registration cookie를 만료시키고 refresh cookie를 발급한다.
- Web session 갱신 시 refresh token을 회전시키고 새 refresh cookie를 발급한다.
- Web 로그아웃 시 refresh cookie를 만료시킨다.

## 플랫폼별 OIDC 진입점

| 플랫폼 | Kakao | Apple |
| --- | --- | --- |
| Android Native | Native ID Token endpoint | Browser authorization → Android handoff |
| iOS Native | Native ID Token endpoint | Native ID Token + authorization code endpoint |
| Web | Browser authorization/callback | Browser authorization/form_post callback |

## API 목록

| Method | Path | 설명 |
| --- | --- | --- |
| `POST` | `/api/auth/oidc/kakao/native-authentications` | Kakao Native OIDC 인증 |
| `POST` | `/api/auth/oidc/apple/native-authentications` | Apple iOS Native OIDC 인증 |
| `GET` | `/api/auth/oidc/kakao/authorization-requests` | Kakao Web 로그인 시작 |
| `GET` | `/api/auth/oidc/apple/authorization-requests` | Apple Web/Android 로그인 시작 |
| `GET` | `/api/auth/oidc/kakao/callback` | Kakao Web callback |
| `POST` | `/api/auth/oidc/apple/callback` | Apple Web/Android form_post callback |
| `POST` | `/api/auth/oidc/mobile-handoffs` | Android handoff code 소비 |
| `POST` | `/api/users` | OIDC 가입 완료 및 User 생성 |
| `POST` | `/api/auth/session-renewals` | 세션 갱신과 refresh token 회전 |
| `DELETE` | `/api/auth/sessions/current` | 현재 세션 로그아웃 |

## 1. Kakao Native OIDC 인증

`POST /api/auth/oidc/kakao/native-authentications`

Android/iOS 클라이언트가 Kakao에서 받은 ID Token과 Kakao OIDC 요청에 사용한 원본 nonce를 서버로 전달한다.

### Request

```json
{
  "idToken": "<kakao-id-token>",
  "nonce": "<raw-nonce>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `idToken` | string | yes | Kakao OIDC ID Token |
| `nonce` | string | yes | 클라이언트가 Kakao 요청에 사용한 원본 nonce |

### Response

- `200 OK`: `AuthenticationResponse`
  - 기존 User: `SIGNED_IN`
  - 신규 User: `SIGNUP_REQUIRED`
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_FAILED`: ID Token/nonce 검증 실패 또는 credential 재사용

## 2. Apple Native OIDC 인증

`POST /api/auth/oidc/apple/native-authentications`

iOS 클라이언트가 Apple에서 받은 ID Token, authorization code와 원본 nonce를 전달한다. Android의 Apple 로그인은 이 endpoint 대신 browser/handoff 흐름을 사용한다.

### Request

```json
{
  "idToken": "<apple-id-token>",
  "authorizationCode": "<apple-authorization-code>",
  "nonce": "<raw-nonce>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `idToken` | string | yes | Apple OIDC ID Token |
| `authorizationCode` | string | yes | Apple authorization code |
| `nonce` | string | yes | 클라이언트가 Apple 요청에 사용한 원본 nonce |

### Response

- `200 OK`: `AuthenticationResponse`
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_FAILED`: ID Token/code/nonce 검증 실패 또는 credential 재사용

## 3. Kakao Web 로그인 시작

`GET /api/auth/oidc/kakao/authorization-requests`

서버가 state와 nonce를 생성·저장하고 Kakao authorization endpoint로 이동시킨다.

### Request

body와 query parameter가 없다.

### Response

- `302 Found`
  - `Location`: Kakao authorization URL
- `400 INVALID_REQUEST`: authorization 요청 생성 실패
- `401 AUTHENTICATION_FAILED`: OIDC 로그인이 비활성화됨

## 4. Apple Browser 로그인 시작

`GET /api/auth/oidc/apple/authorization-requests?client={client}`

Web 또는 Android browser flow를 시작한다.

### Request

| query | type | required | values | 설명 |
| --- | --- | --- | --- | --- |
| `client` | string | yes | `WEB`, `ANDROID` | callback 완료 후 반환할 클라이언트 |

### Response

- `302 Found`
  - `Location`: Apple authorization URL
- `400 INVALID_REQUEST`: client enum 또는 authorization 요청 오류
- `401 AUTHENTICATION_FAILED`: OIDC 로그인이 비활성화됨

## 5. Kakao Web callback

`GET /api/auth/oidc/kakao/callback?code={code}&state={state}`

Kakao가 호출하는 callback이다. 클라이언트가 직접 credential을 만들어 호출하지 않는다.

### Request

| query | type | required | 설명 |
| --- | --- | --- | --- |
| `code` | string | yes | Kakao authorization code |
| `state` | string | yes | 로그인 시작 시 서버가 발급한 일회용 state |

### Response

- `302 Found`
  - 기존 User `Location`: `{WEB_APP_ORIGIN}/auth/callback?result=SIGNED_IN`
  - 신규 User `Location`: `{WEB_APP_ORIGIN}/auth/callback?result=SIGNUP_REQUIRED`
  - 기존 User: `Set-Cookie`로 refresh cookie 발급
  - 신규 User: `Set-Cookie`로 registration cookie 발급
- `400 INVALID_REQUEST`: callback parameter 또는 결과 구성 오류
- `401 AUTHENTICATION_FAILED`: Provider code/token 검증 실패
- `401 AUTHENTICATION_STATE_INVALID`: state 만료 또는 재사용

## 6. Apple Browser callback

`POST /api/auth/oidc/apple/callback`

Apple의 `form_post` callback이다. 최초 authorization 요청의 `client`에 따라 Web 또는 Android로 반환한다.

### Request

Content-Type은 Apple callback의 `application/x-www-form-urlencoded`다.

| form field | type | required | 설명 |
| --- | --- | --- | --- |
| `code` | string | yes | Apple authorization code |
| `id_token` | string | no | Apple form_post ID Token |
| `state` | string | yes | 로그인 시작 시 서버가 발급한 일회용 state |

### Response

- `302 Found`
  - Web: Kakao callback과 같은 결과 URL 및 HttpOnly cookie
  - Android: `{ANDROID_AUTH_RETURN_URI}?handoffCode=<handoff-code>`
- `400 INVALID_REQUEST`: callback parameter 또는 반환 URI 구성 오류
- `401 AUTHENTICATION_FAILED`: Provider code/token 검증 실패
- `401 AUTHENTICATION_STATE_INVALID`: state 만료 또는 재사용

Android의 `handoffCode`는 Provider token이 아니며 `/api/auth/oidc/mobile-handoffs`에서 한 번만 소비한다.

## 7. Android OIDC handoff 소비

`POST /api/auth/oidc/mobile-handoffs`

### Request

```json
{
  "code": "<handoff-code>"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `code` | string | yes | Apple browser callback이 Android로 전달한 일회용 handoff code |

### Response

- `200 OK`: `AuthenticationResponse`
- `400 INVALID_REQUEST`: JSON 또는 요청 값 오류
- `401 AUTHENTICATION_STATE_INVALID`: handoff code 만료 또는 재사용

## 8. User 가입 완료

`POST /api/users`

OIDC 인증 후 발급된 registration token을 소비해 User를 생성한다. 이 endpoint가 성공하면 회원가입 자체는 완료된다. Membership 승인 처리는 별도 기능이다.

### Request — Native

```json
{
  "registrationToken": "<registration-token>",
  "name": "홍길동",
  "phoneNumber": "+821012345678"
}
```

### Request — Web

Web은 HttpOnly registration cookie를 사용하므로 body의 `registrationToken`을 생략할 수 있다.

```json
{
  "name": "홍길동",
  "phoneNumber": "+821012345678"
}
```

| field | type | required | 설명 |
| --- | --- | --- | --- |
| `registrationToken` | string | Native: yes, Web cookie: no | 일회용 가입 토큰 |
| `name` | string | yes | 사용자 이름 |
| `phoneNumber` | string | yes | E.164 형식 전화번호. SMS 인증은 현재 수행하지 않음 |

### Response

- `200 OK`: `SIGNED_IN` `AuthenticationResponse`
  - Native: refresh token을 body에 포함
  - Web: registration cookie 만료 + refresh cookie 발급, body의 refresh token은 `null`
- `400 INVALID_REQUEST`: 전화번호 형식 또는 JSON 오류
- `401 AUTHENTICATION_FAILED`: registration token이 body/cookie 모두 없음
- `401 AUTHENTICATION_STATE_INVALID`: registration token 만료 또는 재사용
- `409 USER_ALREADY_EXISTS`: 동일 OIDC identity 또는 전화번호의 User 존재

## 9. 세션 갱신

`POST /api/auth/session-renewals`

refresh token은 갱신할 때 회전한다. 이전 refresh token은 다시 사용할 수 없다.

### Request — Native

```json
{
  "refreshToken": "<refresh-token>"
}
```

### Request — Web

body 없이 HttpOnly refresh cookie를 전송한다.

| 입력 | required | 설명 |
| --- | --- | --- |
| body `refreshToken` | Native: yes | Native 앱이 저장한 refresh token |
| `yapp_refresh_token` cookie | Web: yes | 기본 이름이며 환경 설정으로 변경 가능 |

### Response

- `200 OK`: `SIGNED_IN`과 새 `SessionResponse`
  - Native: 회전된 refresh token을 body에 포함
  - Web: 회전된 refresh cookie를 발급하고 body의 refresh token은 `null`
- `400 INVALID_REQUEST`: JSON 오류
- `401 AUTHENTICATION_FAILED`: body/cookie에 refresh token이 없음
- `401 AUTHENTICATION_STATE_INVALID`: refresh token 만료, 폐기 또는 재사용

## 10. 현재 세션 로그아웃

`DELETE /api/auth/sessions/current`

### Request

- Native: 선택적으로 `{ "refreshToken": "<refresh-token>" }` body 전달
- Web: 선택적으로 HttpOnly refresh cookie 전달
- token이 없어도 멱등하게 완료한다.

### Response

- `204 No Content`: 세션 폐기 또는 이미 로그아웃된 상태
- `400 INVALID_REQUEST`: JSON 오류

Web refresh cookie가 존재하면 만료된 `Set-Cookie` header를 함께 반환한다.

## API 변경 체크리스트

API를 추가·수정·삭제하는 작업은 다음을 함께 확인한다.

1. Controller mapping과 HTTP DTO
2. Swagger `@Operation`, request/parameter, success/error `@ApiResponse`
3. 이 문서의 API 목록과 상세 request/response/error
4. 공유 DTO, 공통 exception mapping, cookie/header, redirect, enum 변경의 영향 API
5. Controller/acceptance test와 `/v3/api-docs` integration test
6. 클라이언트가 사용하는 field/status/error code의 하위 호환성
