# Staff 계정 DB 운영 절차

Staff 계정은 일반 User와 완전히 분리되어 있으며 공개 생성·재설정·삭제 API를 제공하지 않는다. 권한을 가진 DBA만 아래 절차를 실행하고, 실제 로그인 아이디와 비밀번호는 저장소·이슈·task note·명령 이력에 남기지 않는다.

## 사전 조건

- PostgreSQL `pgcrypto` extension과 Flyway V25 migration이 적용되어 있어야 한다.
- 비밀번호는 비어 있지 않고 UTF-8 기준 72 bytes 이하여야 한다.
- 표시명은 DB 기본값과 제약 조건에 따라 항상 `얍 운영진`이다.
- SQL client의 bind parameter 또는 secret 입력 기능을 사용한다. 아래 `:login_id`, `:password`는 placeholder다.

V25 적용 전에 존재하던 legacy Staff 감사 주체는 업무 데이터의 제약과 감사 연속성을 보존하기 위해 `__legacy_audit__` 계정 하나로 치환된다. 이 계정의 비밀번호는 migration이 무작위로 생성해 폐기하므로 로그인에 사용할 수 없다. 일반 운영진에게 전달하거나 비밀번호를 재설정해 활성 계정으로 사용하지 않는다.

## 계정 생성

```sql
BEGIN;

INSERT INTO staff (login_id, password_hash)
VALUES (
    :login_id,
    crypt(:password, gen_salt('bf', 12))
);

COMMIT;
```

생성 뒤에는 비밀번호 hash만 저장되었고 `display_name`이 `얍 운영진`인지 확인한다. hash 원문이나 비밀번호를 조회 결과와 운영 로그에 출력하지 않는다.

```sql
SELECT id, login_id, display_name
FROM staff
WHERE login_id = :login_id;
```

## 비밀번호 재설정

재설정과 기존 Staff 세션 폐기를 같은 transaction에서 처리한다. `FOR UPDATE`로 대상 계정을 잠가 동시에 진행되는 재설정 작업을 직렬화한다.

```sql
BEGIN;

SELECT id
FROM staff
WHERE login_id = :login_id
FOR UPDATE;

UPDATE staff
SET password_hash = crypt(:new_password, gen_salt('bf', 12))
WHERE login_id = :login_id;

DELETE FROM staff_sessions
WHERE staff_id = (
    SELECT id
    FROM staff
    WHERE login_id = :login_id
);

COMMIT;
```

대상 행이 존재하지 않거나 `UPDATE` 결과가 정확히 1행이 아니면 commit하지 않는다. 재설정 후 기존 Staff access token은 모두 무효이며 새 비밀번호로 다시 로그인해야 한다.

## 계정 삭제

계정 생명주기는 DBA가 직접 관리한다. 삭제 전 해당 Staff가 남긴 어드민 감사 데이터의 외래 키를 확인한다. 감사 데이터가 참조하는 계정은 임의로 삭제하거나 참조를 우회하지 않는다.

삭제가 정책상 승인되고 참조가 없는 경우에만 다음 transaction을 실행한다. `staff_sessions`는 외래 키의 `ON DELETE CASCADE`로 함께 삭제된다.

```sql
BEGIN;

SELECT id
FROM staff
WHERE login_id = :login_id
FOR UPDATE;

DELETE FROM staff
WHERE login_id = :login_id;

COMMIT;
```

운영진 애플리케이션 자체에는 계정 생성, 비활성화 또는 삭제 권한이 없다.
