# 아멘모아 인증

## 기본 인증 모드

`AUTH_MODE=supabase`가 기본입니다. Flutter가 Supabase 인증을 사용하고 Spring Security가 해당 프로젝트의 공개 키로 요청 토큰을 검증합니다. `SUPABASE_URL`에는 Flutter가 연결하는 것과 같은 프로젝트 URL을 지정합니다. Supabase 모드는 공개 JWKS에서 ES256 또는 RS256 검증 키를 가져옵니다.

`GET /api/v1/me`의 첫 인증 요청에서 Supabase 사용자 UUID(`sub`)에 대응하는 MySQL `accounts` 행을 만듭니다. 같은 이메일의 기존 Spring 계정은 별개의 ID를 유지합니다. 응답의 `id`는 MySQL 숫자 ID이며 이메일이 없는 Supabase 계정은 `email`이 `null`일 수 있습니다. Supabase의 로그인 이력은 Supabase Auth에서 확인합니다.

Flutter는 세션을 확인한 뒤 `/api/v1/me`를 호출합니다. 웹 배포에서는 같은 출처의 `/api/` 프록시를 사용하고, 모바일·데스크톱 빌드에서는 `--dart-define=API_BASE_URL=https://<api-host>`로 백엔드 주소를 지정합니다.

## Supabase 닉네임

Flutter는 로그인 토큰으로 닉네임 사용 가능 여부를 확인하고, 저장할 때 서버가 같은 조건을 다시 검사합니다. Supabase와 Spring 계정은 MySQL `accounts.nickname_key`의 고유 제약을 공유합니다. 본인이 사용 중인 닉네임은 계속 사용할 수 있습니다.

처음 조회할 때 기존 Supabase 프로필의 닉네임이 유효하고 비어 있는 키라면 해당 회원에 연결합니다. 이미 다른 계정이 같은 닉네임을 사용 중이면 `nicknameRegistered=false`를 반환해 새 닉네임을 입력하게 합니다. 등록한 닉네임은 MySQL에서 관리하므로 새 토큰의 예전 프로필 정보로 덮어쓰이지 않습니다.

## 이메일 중복 확인 설정

Flutter 가입 화면은 `POST /api/v1/auth/email-availability`로 이메일을 사전 확인합니다. 서버의 인증 모드에 따라 Supabase 계정 또는 Spring 계정을 조회합니다. 어느 모드든 실제 가입 시 인증 서버가 중복을 최종 판단합니다.

Supabase 모드에서는 Flutter 및 백엔드와 연결된 동일 프로젝트의 **SQL Editor**에서 [이메일 조회 SQL](../scripts/supabase/email_availability.sql)을 적용하고, 백엔드 실행 환경에 그 프로젝트의 `SUPABASE_SECRET_KEY`(`sb_secret_…`)를 등록합니다. Pi 5에서는 `amenmoa-dev-secrets`의 같은 이름의 키를 사용합니다. 키는 서버 환경에만 저장합니다.

개발 웹은 같은 출처의 `/api/` 프록시를 사용합니다. Mac에서 Flutter 웹을 별도로 실행할 때는 `flutter run -d chrome --web-hostname localhost --web-port 3000 --dart-define=API_BASE_URL=http://127.0.0.1:8080`을 사용합니다. 모바일과 데스크톱에는 접근 가능한 Kotlin API 주소를 `API_BASE_URL`로 지정합니다.

중복 확인은 가입 여부를 공개합니다. 백엔드 인스턴스당 분당 120건으로 제한합니다. Supabase가 확인한 중복 결과는 Redis에 15초간 캐시하며, Redis 키에는 이메일의 HMAC을 사용합니다. Redis에 오류가 나거나 캐시가 없으면 Supabase에 조회합니다. Supabase 설정이 빠졌거나 조회가 실패하면 HTTP 503을 반환합니다.

## Spring 자체 인증으로 전환

백엔드를 `AUTH_MODE=spring`으로 시작하고 기존 `AUTH_JWT_SECRET`과 `AUTH_REDIS_URL`을 설정합니다. Flutter는 `--dart-define=AUTH_MODE=spring`과 필요한 경우 `--dart-define=API_BASE_URL=https://<api-host>`를 사용해 다시 빌드합니다. 웹은 같은 출처의 `/api/`를 기본으로 사용합니다.

Supabase 모드에서는 이메일 인증 뒤 앱에서 비밀번호로 로그인하면 `POST /api/v1/auth/supabase/login`이 동일한 비밀번호를 Supabase에 검증하고 MySQL의 기존 회원 행에 BCrypt 해시를 저장합니다. 이메일 인증 링크를 쓰는 경우 앱에서 인증 완료를 누를 때 이 로그인을 실행합니다. 코드로 인증한 경우 첫 이메일·비밀번호 로그인에서 저장합니다. 응답의 `spring_credential_status`는 `ready`, `email_conflict`, `mfa_enabled`입니다. 같은 이메일을 쓰는 별도 Spring 계정은 보존하며, Supabase MFA를 사용 중인 회원은 독립 Spring 비밀번호 로그인을 준비할 수 없습니다.

SNS로만 가입한 사용자는 최근 로그인과 확인된 이메일로 **프로필 → 이메일 로그인 비밀번호**에서 Spring용 비밀번호를 설정할 수 있습니다. 이메일 사용자와 SNS 사용자 모두 같은 MySQL ID와 기기 기록을 사용합니다. 백엔드는 `SUPABASE_URL`과 같은 프로젝트의 `SUPABASE_PUBLISHABLE_KEY`로 Supabase Auth를 호출합니다.

Supabase에서 비밀번호를 별도로 변경하거나 재설정하면 앱에서 새 비밀번호로 로그인한 시점에 MySQL 해시가 갱신됩니다. 변경과 앱 로그인이 서로 다른 시점에 일어날 수 있으므로 운영 전환 전에 계정의 비밀번호 동기화를 확인합니다. Spring 모드에서는 MySQL과 Redis로 로그인하며 Supabase와 연결되지 않아도 동작합니다.

## 로컬에서 실행하기

Rancher Desktop의 Moby 엔진에서, 백엔드 프로젝트 루트에서 실행합니다.

```sh
docker --context rancher-desktop compose up -d mysql redis
./gradlew bootRun --args='--spring.profiles.active=local'
```

IntelliJ로 실행한다면 **Active profiles**에 `local`을 입력합니다. Spring 모드를 테스트할 때는 **Environment variables**에 `AUTH_MODE=spring`과 `AUTH_JWT_SECRET`을 추가합니다. Spring 서명 키는 환경별로 보관하고 재사용합니다.

로컬 Redis 주소는 기본적으로 `redis://127.0.0.1:6379`이며 `AUTH_REDIS_URL`로 바꿀 수 있습니다. `dev`, `staging`, `prod`에서는 `AUTH_REDIS_URL`을 지정합니다.

Flyway V2는 `auth_sample_users`를 `accounts`로 바꾸고 기존 회원 행을 보존합니다. V3은 `auth_login_history`를 생성하고, V4는 Supabase 사용자 ID를 연결합니다. V5는 Supabase 이메일과 로그인 제공자를 저장하고 V6는 Spring 비밀번호 확인 시각을 추가합니다. [DB 스키마와 테이블 준비](../README.md#db-스키마와-테이블-준비)

## API 호출 순서

모든 경로 앞에 `/api/v1`이 붙습니다. `GET /me`와 `POST /auth/email-availability`는 두 모드에서 지원합니다. `POST /auth/supabase/login`과 `PUT /me/spring-password`는 Supabase 모드에서 지원합니다. `POST /users/nickname-availability`는 두 모드에서 지원하며 Supabase 모드에서는 Bearer 토큰이 필요합니다. `PUT /me/nickname`은 Supabase 모드에서 지원합니다. 나머지 인증 경로는 Spring 모드에서 사용합니다. 요청 본문은 JSON입니다.

| 메서드와 경로 | 요청 | 성공 응답 |
| --- | --- | --- |
| POST `/auth/email-availability` | `{"email":"member@example.com"}` | 200, `{"available":true}` |
| POST `/users/nickname-availability` | `{"nickname":"기도모아"}` | 200, `{"available":true}` |
| PUT `/me/nickname` | Supabase Bearer 토큰 및 `{"nickname":"기도모아"}` | 200, 등록된 닉네임과 회원 정보 |
| POST `/auth/signup` | `email`, `nickname`, `password` | 201, `id`(숫자)·`email`·`nickname` |
| POST `/auth/supabase/login` | `email`, `password` | 200, Supabase 세션 필드 및 `spring_credential_status` |
| PUT `/me/spring-password` | Supabase Bearer 토큰 및 SNS 계정의 새 `password` | 204 |
| POST `/auth/login` | `email`, `password` | 200, `accessToken`, `refreshToken`, `tokenType`, `expiresIn`(초) |
| GET `/me` | `Authorization: Bearer <accessToken>` | 200, `id`(숫자)·`email`·`nickname` |
| POST `/auth/refresh` | `{"refreshToken":"..."}` | 200, 새 토큰 쌍 |
| POST `/auth/logout` | `Authorization: Bearer <accessToken>` | 204 |

```sh
curl -i http://localhost:8080/api/v1/auth/signup \
  -H 'Content-Type: application/json' \
  -d '{"email":"member@example.com","nickname":"기도모아","password":"example-password-123"}'
```

가입 후 로그인 요청으로 토큰을 발급받습니다. 중복 확인 결과는 조회 시점의 상태이며, 최종 가입 시 MySQL의 UNIQUE 제약이 동시 요청에서 중복을 차단합니다. 인증 및 API 오류 본문은 `{"code":"...","message":"..."}` 형식입니다(`message`가 없는 경우 `code`만 반환). Bearer 토큰 검증에서 거부된 경우 Spring Security가 HTTP 401과 인증 헤더를 반환합니다.

| 상태 | 주요 오류 코드 |
| --- | --- |
| 400 | `INVALID_REQUEST`, `INVALID_EMAIL`, `INVALID_NICKNAME`, `INVALID_PASSWORD` |
| 401 | `INVALID_CREDENTIALS`, `INVALID_REFRESH_TOKEN` |
| 409 | `EMAIL_TAKEN`, `NICKNAME_TAKEN` |
| 503 | `AUTH_TEMPORARILY_UNAVAILABLE` |

- 이메일은 앞뒤 공백을 제거하고 소문자로 저장합니다.
- 닉네임은 앞뒤 공백을 없애고 Unicode NFC로 정규화합니다. 길이는 화면상 문자 단위로 2~20자이며 비교할 때 대소문자를 구분하지 않습니다.
- 비밀번호는 12자 이상(Unicode 코드 포인트 기준), UTF-8 72바이트 이하이고 공백만 입력할 수 없습니다. MySQL에는 BCrypt 해시가 저장됩니다.

## 로그인 이력

`POST /api/v1/auth/login`에서 세션을 발급하면 `SUCCESS`, 입력한 자격 증명을 거절하면 `FAILURE`를 저장합니다. 이력은 계정 ID, 결과, 발생 시각으로 제한합니다. 계정을 확인하기 전에 거절했거나 계정을 찾지 못한 경우 `account_id`는 `NULL`입니다. 계정이 삭제되면 남은 이력의 `account_id`도 `NULL`이 됩니다.

이력 저장에 실패하면 서버에 경고를 남기고 원래 로그인 응답을 반환합니다. 이 테이블은 Spring 모드의 이메일 로그인 요청을 기록합니다.

## 코드를 읽는 순서

1. `domain.auth.controller`에서 HTTP 요청을 받고 서비스를 호출합니다. `dto.request`는 요청 필드를 받고 `dto.response`는 공개할 필드만 담습니다. [AuthController.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/controller/AuthController.kt), [SignupRequest.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/dto/request/SignupRequest.kt), [AccountResponse.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/dto/response/AccountResponse.kt)
2. `domain.auth.service`에서 가입 입력 검증과 정규화, 중복 확인, 비밀번호 비교를 처리합니다. `domain.user`의 JPA 엔티티와 저장소는 MySQL의 `accounts` 테이블에 연결됩니다. [AccountService.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/service/AccountService.kt), [Account.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/user/entity/Account.kt), [AccountRepository.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/user/repository/AccountRepository.kt)
3. `AuthTokens`는 15분짜리 access JWT를 서명하고, 최대 7일간 유효한 refresh token의 해시와 회원 ID를 Redis에 저장합니다. 같은 refresh token으로 동시에 갱신하면 한 요청만 성공합니다. 클라이언트는 새 토큰 쌍을 함께 저장해야 합니다. 로그아웃은 Redis 세션을 지워 갱신을 막으며, 이미 발급된 access JWT는 만료까지 유효합니다. [AuthTokens.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/service/AuthTokens.kt)
4. `global.security`에서 공개 경로와 JWT 검증 규칙을 설정합니다. 인증 예외 처리기는 서비스 예외를 HTTP 상태와 오류 코드로 매핑합니다. [AuthSecurityConfiguration.kt](../src/main/kotlin/com/moa/amenmoa/api/global/security/AuthSecurityConfiguration.kt), [AuthExceptionHandler.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/exception/AuthExceptionHandler.kt), [ErrorResponse.kt](../src/main/kotlin/com/moa/amenmoa/api/global/response/ErrorResponse.kt)

통합 테스트는 별도의 MySQL·Redis 컨테이너로 가입부터 로그아웃까지 확인합니다. [AuthIntegrationTests.kt](../src/test/kotlin/com/moa/amenmoa/api/AuthIntegrationTests.kt)

## Java 개발자를 위한 Kotlin 작성 규칙

- 의존성은 주 생성자의 `private val`로 주입합니다. 지역 변수도 재할당이 필요할 때만 `var`를 사용합니다. [AuthController.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/controller/AuthController.kt)
- 값이 없을 수 있으면 반환 타입에 `?`를 붙입니다. `findByEmail`은 `Account?`를 반환합니다. `?.`로 값이 있을 때만 접근하고, 값이 필수인 경로는 `?: throw`로 실패를 처리합니다. [AccountRepository.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/user/repository/AccountRepository.kt), [AuthController.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/controller/AuthController.kt)
- Bean Validation이 필드를 검사하도록 Kotlin의 `@field:Email`을 사용합니다. 비밀번호나 토큰을 담는 DTO는 자동 생성된 `toString()`에 원문이 포함되지 않도록 일반 `class`로 선언합니다. [AccountService.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/service/AccountService.kt), [LoginRequest.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/dto/request/LoginRequest.kt), [TokenResponse.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/auth/dto/response/TokenResponse.kt)
- JPA 엔티티는 일반 `class`로 선언하고 DB에서 생성하는 ID의 변경 범위를 제한합니다. 스키마 변경이 필요하면 적용된 Flyway 파일을 보존하고 다음 버전의 파일을 추가합니다. Hibernate의 `ddl-auto: validate`는 매핑과 스키마가 일치하는지 시작 시 확인합니다. [Account.kt](../src/main/kotlin/com/moa/amenmoa/api/domain/user/entity/Account.kt), [Flyway 마이그레이션](../src/main/resources/db/migration/), [application.yaml](../src/main/resources/application.yaml)

## Spring 자체 인증의 공개 서비스 전환 전 남은 작업

- 이메일 소유 확인, 인증 메일 재전송, 미인증 계정의 로그인 차단, 비밀번호 재설정을 연결합니다. 인증 링크나 코드에는 만료 시간과 일회 사용 제약을 두어야 합니다.
- 로그인·가입·중복 확인·인증 메일에 서버 측 요청 제한과 모니터링을 적용합니다. 이메일 중복 확인은 가입 여부를 노출하므로 공개 경로로 계속 제공할지도 결정합니다.
- Flutter의 Spring 모드는 기존 계정 로그인을 지원합니다. 신규 가입과 이메일 인증을 준비합니다.
- 배포 환경마다 서명 키, HTTPS와 운영용 Redis 연결을 구성합니다. Redis 세션을 잃으면 사용자가 다시 로그인해야 합니다.
