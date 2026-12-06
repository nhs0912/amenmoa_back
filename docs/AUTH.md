# 아멘모아 이메일 인증

Spring Boot에서 이메일 가입, 로그인, 토큰 갱신, 로그아웃을 처리합니다. 회원 정보와 비밀번호 해시는 MySQL에 저장하고, 로그인 세션은 Redis에서 관리합니다. Flutter 앱은 현재 Supabase에 연결돼 있으며, 전환할 때까지 기존 로그인 흐름을 사용합니다.

## 로컬에서 실행하기

Rancher Desktop의 Moby 엔진에서, 백엔드 프로젝트 루트에서 실행합니다.

```sh
docker --context rancher-desktop compose up -d mysql redis
export AUTH_JWT_SECRET="$(openssl rand -hex 32)"
./gradlew bootRun --args='--spring.profiles.active=local'
```

IntelliJ로 실행한다면 **Active profiles**에 `local`을 입력하고, **Environment variables**에 `AUTH_JWT_SECRET`을 추가합니다. 모든 환경에 서명 키가 필요합니다. 키를 바꾸면 이전 access token의 서명 검증에 실패하므로 동일한 배포 환경에서는 키를 안전하게 보관해 재사용합니다.

로컬 Redis 주소는 기본적으로 `redis://127.0.0.1:6379`이며 `AUTH_REDIS_URL`로 바꿀 수 있습니다. `dev`, `staging`, `prod`에서는 `AUTH_REDIS_URL`을 지정합니다.

Flyway V2는 `auth_sample_users`를 `accounts`로 바꾸고 기존 회원 행을 보존합니다. V3은 `auth_login_history`를 생성합니다. 이전 학습용 인증 토큰은 다시 사용할 수 없으므로 전환 후 새 API에서 로그인합니다. [DB 스키마와 테이블 준비](../README.md#db-스키마와-테이블-준비)

## API 호출 순서

모든 경로 앞에 `/api/v1`이 붙습니다. 요청 본문은 JSON입니다.

| 메서드와 경로 | 요청 | 성공 응답 |
| --- | --- | --- |
| POST `/auth/email-availability` | `{"email":"member@example.com"}` | 200, `{"available":true}` |
| POST `/users/nickname-availability` | `{"nickname":"기도모아"}` | 200, `{"available":true}` |
| POST `/auth/signup` | `email`, `nickname`, `password` | 201, `id`(숫자)·`email`·`nickname` |
| POST `/auth/login` | `email`, `password` | 200, `accessToken`, `refreshToken`, `tokenType`, `expiresIn`(초) |
| GET `/me` | `Authorization: Bearer <accessToken>` | 200, `id`(숫자)·`email`·`nickname` |
| POST `/auth/refresh` | `{"refreshToken":"..."}` | 200, 새 토큰 쌍 |
| POST `/auth/logout` | `Authorization: Bearer <accessToken>` | 204 |

```sh
curl -i http://localhost:8080/api/v1/auth/signup \
  -H 'Content-Type: application/json' \
  -d '{"email":"member@example.com","nickname":"기도모아","password":"example-password-123"}'
```

가입 후 로그인 요청으로 토큰을 발급받습니다. 중복 확인 결과는 조회 시점의 상태이며, 최종 가입 시 MySQL의 UNIQUE 제약이 동시 요청에서 중복을 차단합니다. 인증 API의 오류 본문은 `{"code":"..."}` 형식입니다. Bearer 토큰 검증에서 거부된 경우 Spring Security가 HTTP 401과 인증 헤더를 반환합니다.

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

이력 저장에 실패하면 서버에 경고를 남기고 원래 로그인 응답을 반환합니다. 앱에서 발생한 로그인은 Flutter가 Spring Boot 인증으로 전환한 뒤부터 이 테이블에 기록됩니다.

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

## 공개 서비스 전환 전 남은 작업

- 이메일 소유 확인, 인증 메일 재전송, 미인증 계정의 로그인 차단, 비밀번호 재설정을 연결합니다. 인증 링크나 코드에는 만료 시간과 일회 사용 제약을 두어야 합니다.
- 로그인·가입·중복 확인·인증 메일에 서버 측 요청 제한과 모니터링을 적용합니다. 이메일 중복 확인은 가입 여부를 노출하므로 공개 경로로 계속 제공할지도 결정합니다.
- Flutter에서 실제 백엔드 인증 API와 안전한 토큰 저장을 연결합니다. 현재 프런트가 요구하는 이메일 인증과 가입 후 닉네임 설정 흐름을 백엔드 계약과 맞추고, 기존 Supabase 계정과 회원별 데이터의 이전 방식을 정합니다.
- 배포 환경마다 서명 키, HTTPS와 운영용 Redis 연결을 구성합니다. Redis 세션을 잃으면 사용자가 다시 로그인해야 합니다.
