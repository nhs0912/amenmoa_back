# 아멘모아 (AmenMoa)

함께 모으는 기도 — 기도 제목을 나누고, 서로를 위해 기도하고, 기도 시간을 기록하는 소셜 기도 앱입니다.

*A social prayer app for sharing prayer topics, praying for one another, and tracking prayer time.*

## 주요 기능 / Features

- 기도 피드: 기도 제목 공유, 댓글·답글, 하트, 멘션
- 기도방/모임: 초대 링크, 실시간 기도방, 그룹 공지
- 기도 기록: 기도 타이머, 기록 캘린더, 상호 기도 캘린더
- 알림: 웹 푸시, 기도 알림 설정, 팔로우
- 인증: 이메일 가입/인증, 소셜 로그인(Apple/Google/Kakao/LINE), Supabase ↔ Spring 자체 인증 전환
- 다국어: 한국어/영어/일본어

## 시스템 구성도 / System Architecture

```mermaid
flowchart TB
    subgraph Client["클라이언트 / Client"]
        FL["Flutter App<br/>iOS · Android · Web"]
        LA["iOS Live Activity<br/>Prayer Timer Widget (Swift)"]
        FL --- LA
    end

    subgraph Backend["백엔드 / Backend (amenmoa_back)"]
        API["Kotlin · Spring Boot 4.1<br/>Spring Security (OAuth2) · JPA"]
        FW["Flyway Migrations<br/>V1–V36"]
        API --- FW
    end

    subgraph Data["데이터 / Data"]
        MY[("MySQL 8.4")]
        RD[("Redis")]
        SB["Supabase<br/>Auth"]
    end

    subgraph Infra["인프라 / Infrastructure (moa-gitops)"]
        GH["GitHub Actions<br/>CI: Backend · Flutter · iOS"]
        DK["Docker Images"]
        AR["Argo CD<br/>GitOps Sync"]
        K8["Kubernetes<br/>Kustomize base/overlay<br/>dev · stg · prod"]
        CM["cert-manager<br/>Let's Encrypt"]
        GH --> DK --> AR --> K8
        CM --- K8
    end

    FL -->|"REST API"| API
    FL -->|"Auth"| SB
    API --> MY
    API --> RD
    API -->|"JWT 검증"| SB
    K8 -.->|"배포 / Deploy"| API
    K8 -.->|"배포 / Deploy"| FL
```

## 기술 스택 / Tech Stack

| 영역 | 기술 |
| --- | --- |
| 프론트엔드 | Flutter (iOS/Android/Web), iOS Live Activity 위젯(Swift) |
| 백엔드 | Kotlin, Spring Boot 4.1, Spring Security(OAuth2), JPA, Flyway |
| 데이터 | MySQL 8.4, Redis, Supabase |
| 인프라 | Docker, Kubernetes, Argo CD(GitOps), cert-manager, GitHub Actions |
| 테스트 | JUnit 5, Testcontainers(MySQL/Redis), Flutter test |

## 아키텍처 / Architecture

- 프론트엔드: feature 단위 구조(auth, prayer_feed, prayer_topics, groups, profile), data/domain/presentation 계층 분리
- 백엔드: 도메인 중심 패키지 구조, Flyway 마이그레이션으로 스키마 버전 관리
- 배포: moa-gitops 저장소에서 Kustomize base/overlay로 환경 분리, Argo CD로 동기화
- CI: GitHub Actions로 백엔드/Flutter/iOS 빌드·테스트 자동화

## 개발 방식 / Development Approach

AI 코딩 도구(Codex, Antigravity)를 페어 프로그래밍 파트너로 활용해 개발했습니다.
아키텍처 설계, 기술 선택, 코드 리뷰와 검증은 직접 담당했습니다.

*Built with AI coding tools (Codex, Antigravity) as pair-programming partners.
Architecture, technology choices, code review, and verification were done by me.*

---

# amenmoa-api 환경 설정

공통 설정은 `application.yaml`, 환경별 설정은 `application-{profile}.yaml`에 둡니다. 프로필을 지정하지 않으면 `local`로 실행합니다.

| 환경 | SPRING_PROFILES_ACTIVE |
| --- | --- |
| 로컬 | local (기본값) |
| 개발 | dev |
| 스테이징 | staging |
| 운영 | prod |

## 로컬 실행

Rancher Desktop을 실행한 뒤 백엔드 프로젝트 루트에서 MySQL과 Redis를 시작합니다. MySQL 데이터 볼륨이 비어 있으면 Compose가 `amenmoa` 스키마와 접속 계정을 만듭니다. 앱이 시작되면 Flyway가 회원 테이블과 로그인 이력 테이블을 준비합니다.

```sh
docker --context rancher-desktop compose up -d mysql redis
./gradlew bootRun --args='--spring.profiles.active=local'
```

IntelliJ의 실행 설정에는 활성 프로필 `local`을 지정합니다. 기본 인증은 `supabase`이며 로컬의 `SUPABASE_URL` 기본값은 Flutter의 개발 프로젝트와 같습니다.

## 서버 실행

배포 환경마다 다음 환경 변수를 지정합니다.

```text
SPRING_PROFILES_ACTIVE=dev
DB_URL=jdbc:mysql://<db-host>:3306/amenmoa
DB_USERNAME=<db-user>
DB_PASSWORD=<db-password>
AUTH_MODE=supabase
SUPABASE_URL=https://<project-ref>.supabase.co
PORT=8080
```

스테이징은 `staging`, 운영은 `prod`로 지정합니다. Flutter와 백엔드는 환경별로 같은 Supabase 프로젝트를 사용합니다. 실제 비밀번호와 키는 Git 밖에 보관합니다. `.env` 파일은 Spring Boot가 자동으로 읽지 않습니다.

Spring 자체 인증으로 전환하려면 백엔드에 `AUTH_MODE=spring`, 기존 `AUTH_JWT_SECRET`, `AUTH_REDIS_URL`을 지정하고 Flutter도 같은 모드로 다시 빌드합니다. 기존 Supabase 계정으로 Spring에 로그인하려면 별도 자격 증명 준비가 필요합니다. [인증 모드와 전환 절차](docs/AUTH.md)

개발은 애플리케이션 DEBUG 로그, 스테이징과 운영은 INFO 로그를 사용합니다. MySQL·Redis Testcontainers 기반 통합 테스트를 실행하려면 Docker가 필요합니다.

Mac에서 Rancher Desktop의 Moby 엔진을 시작하면 Gradle 테스트가 `~/.rd/docker.sock`을 기본으로 사용합니다. IntelliJ는 **Run tests using**을 **Gradle**로 설정하면 같은 기본값을 사용합니다. 예전에 실행 설정에 추가한 `DOCKER_HOST`와 `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE`는 제거해도 됩니다. 다른 Docker 호스트를 명시하면 해당 설정을 사용합니다.

## DB 스키마와 테이블 준비

MySQL에서 스키마와 데이터베이스는 같은 단위입니다. 로컬 Compose와 GitOps 개발 환경은 빈 데이터 볼륨을 처음 시작할 때 `amenmoa`를 생성합니다. 외부 MySQL 8.4 서버를 사용할 때는 백엔드 프로젝트 루트에서 DB 관리자 계정으로 스키마를 먼저 만듭니다.

```sh
mysql --host=db-host --port=3306 --user=db-admin --password < scripts/db/create_database.sql
```

`DB_URL`이 `amenmoa`를 가리키게 설정합니다. 같은 계정으로 앱을 실행하고 현재 마이그레이션을 적용하려면 `DB_USERNAME` 계정에 `amenmoa.*` 범위의 `SELECT`, `INSERT`, `UPDATE`, `DELETE`, `CREATE`, `ALTER`, `DROP`, `INDEX`, `REFERENCES` 권한을 부여합니다. 스키마 생성 SQL은 기존 데이터가 있는 서버에서도 다시 실행할 수 있습니다.

앱이 시작되면 Flyway가 [버전별 SQL](src/main/resources/db/migration/)을 적용하고 JPA가 매핑된 테이블을 검증합니다. 새 DB에는 V1부터, 기존 DB에는 아직 적용하지 않은 버전부터 적용합니다. 테이블 추가나 변경은 다음 버전의 `V번호__설명.sql` 파일로 작성하고, 이미 적용한 SQL 파일은 그대로 둡니다.

앱을 시작한 뒤 MySQL에 `amenmoa`를 선택해 연결하고 아래 쿼리로 테이블과 적용 이력을 확인합니다.

```sql
SHOW TABLES;
SELECT version, description, success FROM flyway_schema_history ORDER BY installed_rank;
```

## API 명세

[이메일 인증 안내](docs/AUTH.md)에서 현재 인증 API, 코드 읽는 순서, 배포 전 남은 작업을 확인할 수 있습니다. [백엔드 API 명세서](docs/API_SPEC.md)에서 회원·온보딩, 기도 기록, 기도 피드·모임·기도방·알림의 전체 구현 API 계약을 확인할 수 있습니다.
