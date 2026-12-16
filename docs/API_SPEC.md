# 아멘모아 백엔드 API 명세서

- 버전: 1.0 (Flyway `V1`~`V32` 반영) / 최종 갱신: 2026-12-15
- 상태: **구현 기준 명세**. 인증 전환 및 상세 운영 절차는 [이메일 인증 안내](AUTH.md)를 함께 참고한다.
- 대상: Flutter 앱(Web PWA · iOS · Android) ↔ Spring Boot API (Kotlin / Java 25) / MySQL 8.4 / Redis 7.4

## 1. 아키텍처 및 인증 개요

| 영역 | 현재 구현 | 관련 컨트롤러 |
| --- | --- | --- |
| 인증 · 계정 · 탈퇴 | 기본 `AUTH_MODE=supabase` (JWKS 검증 + MySQL `accounts` 매핑), 선택 `AUTH_MODE=spring` (자체 JWT + Redis 리프레시 토큰), 연락처 이메일 인증(Resend), 7일 유예 탈퇴 배치 | `SupabaseAccountController`, `SupabasePasswordLoginController`, `SupabaseSpringPasswordController`, `AuthController`, `AccountProfileController` |
| 개인 기도 기록 | 계정별 기도 기록 조회·추가·삭제(tombstone 보존), 기존 기기 기록 일괄 이전(`/import`), 피드 기도제목 연동 및 목표 달성 집계 | `PrayerRecordsController` |
| 기도 피드 · 댓글 · 리액션 | 타임라인 7종(`FeedSource`), 기도제목 CRUD·공개범위·표시 설정, 타이머 시작 알림, 참여자·하트 목록, 리액션·리포스트·북마크, 댓글·답글·댓글 하트, `@멘션` | `PrayerFeedController` |
| 회원 · 팔로우 · 활동 캘린더 | 프로필·아바타(PNG)·비공개 계정 설정, 추천·검색, 팔로우/팔로워, 일일 기도 목표·활동 공유·상호 팔로우 기도 캘린더 | `PrayerFeedMemberController` |
| 모임 · 초대 · 라이브 기도방 | 공개/비공개 모임, 단축 초대코드·회원 초대 수락/거절, 모임 공지, 모임장 위임, 라이브/목표 기도방 CRUD·세션 presence heartbeat·실시간 초대 | `PrayerFeedCommunityController` |
| 알림함 · Web Push | 알림 목록·미읽음 수·읽음 처리, 멘션 다이제스트, 알림·미리보기 설정, VAPID 공개키 및 Web Push 구독 관리 | `PrayerFeedNotificationController` |

### 1.1 공통 요청 규칙

- 기본 경로: `/api/v1` (웹 배포에서는 동일 출처 Nginx가 `/api/`를 백엔드로 리버스 프록시)
- 인코딩 및 형식: `Content-Type: application/json; charset=utf-8`
- 인증 헤더: 보호된 경로는 `Authorization: Bearer <accessToken>` 필수
  - `AUTH_MODE=supabase`(기본): Supabase Auth JWT(`ES256`/`RS256` JWKS, `aud=authenticated`, `role=authenticated`, `is_anonymous=false`) 검증 후 `accounts.supabase_user_id`에 매핑
  - `AUTH_MODE=spring`: 백엔드 서명 `HS256` JWT(`sub` = MySQL `accounts.id`) 검증
- **닉네임 온보딩 게이트**: `AUTH_MODE=supabase`에서 아직 닉네임을 등록하지 않은 계정(`nicknameRegistered=false`)이 `/api/v1/prayer-feed/**`를 호출하면 HTTP `403`(`PROFILE_INCOMPLETE`)을 반환한다.

---

## 2. 공통 오류 응답 스키마

모든 API 컨트롤러 예외는 `AuthExceptionHandler`를 통해 동일한 JSON 구조(`ErrorResponse`)로 반환한다.

```json
{
  "code": "NICKNAME_TAKEN",
  "message": "이미 사용 중인 닉네임이에요."
}
```

- `code`는 항상 포함되며 클라이언트 분기 기준으로 사용한다.
- `message`는 사용자 안내 문구가 있을 때 포함된다(`null`이면 생략).
- Spring Security 필터 단계의 토큰 검증 거부는 HTTP `401`과 `WWW-Authenticate` 헤더로 응답한다.

| HTTP 상태 | 주요 `code` | 설명 |
| --- | --- | --- |
| 400 | `INVALID_REQUEST`, `INVALID_EMAIL`, `INVALID_NICKNAME`, `INVALID_PASSWORD`, `INVALID_CONTACT_EMAIL_CODE` | 요청 본문·파라미터 검증 실패 |
| 401 | `UNAUTHENTICATED`, `INVALID_CREDENTIALS`, `INVALID_REFRESH_TOKEN` | 인증 실패 또는 만료·폐기된 토큰 |
| 403 | `PROFILE_INCOMPLETE`, `FORBIDDEN`, `EMAIL_NOT_CONFIRMED`, `USE_EMAIL_PASSWORD_SIGN_IN`, `SUPABASE_MFA_ENABLED`, `SUPABASE_REAUTHENTICATION_REQUIRED`, `SUPABASE_VERIFIED_EMAIL_REQUIRED` | 온보딩 미완료, 이메일 미인증, 접근 권한 부족 |
| 404 | `RESOURCE_NOT_FOUND` | 대상 리소스가 없거나 비공개/권한 범위 밖 |
| 409 | `EMAIL_TAKEN`, `NICKNAME_TAKEN`, `CONFLICT` | 이메일·닉네임 중복 또는 상태 충돌(댓글 비활성화 등) |
| 410 | `ACCOUNT_WITHDRAWAL_PENDING` | 탈퇴 유예 기간 중인 계정 |
| 413 | `PAYLOAD_TOO_LARGE` | 업로드 크기 제한 초과(아바타 이미지 등) |
| 429 | `RATE_LIMITED`, `CONTACT_EMAIL_RATE_LIMITED`, `LOGIN_RATE_LIMITED` | 요청 횟수 제한 초과 |
| 503 | `AUTH_TEMPORARILY_UNAVAILABLE`, `SERVICE_UNAVAILABLE`, `SUPABASE_LOGIN_UNAVAILABLE`, `CONTACT_EMAIL_DELIVERY_UNAVAILABLE`, `ACCOUNT_WITHDRAWAL_UNAVAILABLE`, `SPRING_PASSWORD_UNAVAILABLE` | 외부 인증/메일/캐시/DB 일시 장애 |

---

## 3. 인증 · 계정 · 프로필 API

| 메서드 · 경로 | 인증 / 모드 | 요청 본문 | 성공 응답 |
| --- | --- | --- | --- |
| `POST /api/v1/auth/email-availability` | 공개 / 공통 | `{"email": "member@example.com"}` | `200` — Supabase 모드: `{"available": true, "pendingVerification": false}`, Spring 모드: `{"available": true}` |
| `POST /api/v1/auth/supabase/login` | 공개 / `supabase` | `{"email", "password"}` | `200` — Supabase 세션 + `spring_credential_status` (`ready` \| `email_conflict` \| `mfa_enabled`) |
| `POST /api/v1/users/nickname-availability` | `supabase`: Bearer / `spring`: 공개 | `{"nickname": "기도모아"}` | `200` — `{"available": true}` |
| `GET /api/v1/me` | Bearer / 공통 | 없음 | `200` — `AccountResponse` (`id`, `email`, `nickname`, `nicknameRegistered`, `supabaseUserId`, `name`, `contactEmail`) |
| `PUT /api/v1/me/nickname` | Bearer / `supabase` | `{"nickname": "기도모아"}` | `200` — 갱신된 `AccountResponse` |
| `PUT /api/v1/me/profile` | Bearer / 공통 | `{"userName": "기도모아", "name": "홍길동"}` | `200` — 정규화된 `{"userName", "name"}` |
| `PUT /api/v1/me/spring-password` | Bearer / `supabase` | `{"password": "..."}` | `204` — SNS 전용 계정의 Spring 전환용 비밀번호 저장(최근 10분 내 재인증 및 확인된 이메일 필요) |
| `POST /api/v1/me/contact-email/request` | Bearer / `supabase` | `{"email": "contact@example.com"}` | `204` — 연락처 이메일 변경용 인증코드/링크 발송 |
| `POST /api/v1/me/contact-email/verify` | Bearer / `supabase` | `{"email", "code"}` 또는 `{"linkToken"}` | `204` — 연락처 이메일 검증 및 반영 |
| `POST /api/v1/me/withdrawal` | Bearer / `supabase` | 없음 | `204` — 탈퇴 요청 시각 기록(`AccountWithdrawalBatch`가 7일 경과 후 Supabase 계정 삭제·소유 모임 승계·데이터 정리 수행) |
| `POST /api/v1/auth/signup` | 공개 / `spring` | `{"email", "nickname", "password", "name"?}` | `201` — `AccountResponse` |
| `POST /api/v1/auth/login` | 공개 / `spring` | `{"email", "password"}` | `200` — `TokenResponse` (`accessToken`, `refreshToken`, `tokenType`, `expiresIn`) |
| `POST /api/v1/auth/refresh` | 공개 / `spring` | `{"refreshToken"}` | `200` — 회전된 새 `TokenResponse` |
| `POST /api/v1/auth/logout` | Bearer / `spring` | 없음 | `204` — Redis 리프레시 세션 폐기 |

---

## 4. 개인 기도 기록 API (`/api/v1/prayer-records`)

| 메서드 · 경로 | 요청 | 성공 응답 | 설명 |
| --- | --- | --- | --- |
| `GET /api/v1/prayer-records` | 없음 | `200` `List<PrayerRecord>` (`Cache-Control: no-store`) | 삭제되지 않은 본인 기도 기록 최신순(`prayed_at DESC, entry_id DESC`) 조회 |
| `POST /api/v1/prayer-records` | `PrayerRecord` | `204` | 단일 기도 기록 멱등 저장(`(account_id, entry_id)` 중복 시 무시). 일일 기도 목표 설정 시 달성 알림 트리거 |
| `POST /api/v1/prayer-records/import` | `List<PrayerRecord>` (최대 100건) | `204` | 기기 로컬 기록 일괄 이전(키 정렬 배치 삽입으로 데드락 방지) |
| `DELETE /api/v1/prayer-records/{id}` | 없음 | `204` | 본문·메모를 비우고 `deleted_at` tombstone을 남겨 이전 기기 동기화 시 삭제된 기록이 부활하지 않도록 보호 |

- `PrayerRecord` 필드: `id`(`[A-Za-z0-9_-]{1,64}`), `title`(1~10,000자), `seconds`(0 이상 정수), `date`(ISO-8601 UTC), `note`(최대 50,000자), `kind`(1~64자), `topicId`(선택, 열람 가능한 피드 기도제목 숫자 ID), `topicAuthor`(조회 시 작성자 닉네임), `startedAt`(선택, ISO-8601 UTC).

---

## 5. 기도 피드 · 리액션 · 댓글 API (`/api/v1/prayer-feed`)

`PrayerFeedController`가 담당한다.

| 메서드 · 경로 | 쿼리 / 본문 | 성공 응답 | 설명 |
| --- | --- | --- | --- |
| `GET /api/v1/prayer-feed` | `source`(`ALL`\|`FOLLOWING`\|`GROUPS`\|`MINE`\|`SAVED`\|`REPOSTED`\|`LIKED`), `before`? | `200` `FeedPage` | 공개 범위·팔로우·모임 멤버십이 반영된 피드 타임라인 |
| `POST /api/v1/prayer-feed` | `{"requestId", "title", "body", "visibility", "groupId"?, "tags"}` | `201` `FeedTopic` | 기도제목 작성(`PRIVATE`\|`FOLLOWERS`\|`GROUP`\|`PUBLIC`), `@멘션` 알림 동기화 |
| `GET /api/v1/prayer-feed/{id}` | 없음 | `200` `FeedTopic` | 단건 기도제목 상세(열람 권한 검증 및 좋아요/공유 수 숨김 반영) |
| `PUT /api/v1/prayer-feed/{id}` | `{"title", "body", "tags", "visibility"?, "groupId"?}` | `200` `FeedTopic` | 작성자 기도제목 수정 |
| `PUT /api/v1/prayer-feed/{id}/settings` | `{"visibility"?, "groupId"?, "hideLikeCount"?, "hideShareCount"?, "commentsEnabled"?}` | `200` `FeedTopic` | 공개 범위·카운트 숨김·댓글 허용 여부 변경 |
| `DELETE /api/v1/prayer-feed/{id}` | 없음 | `204` | 작성자 기도제목 삭제 |
| `PUT /api/v1/prayer-feed/{id}/timer-starts/{session}` | `session`(UUID) | `204` | 해당 기도제목으로 기도 타이머 시작 기록 및 작성자 알림 |
| `GET /api/v1/prayer-feed/{id}/prayer-participants` | `before`? | `200` `PrayerParticipantPage` | 해당 기도제목으로 함께 기도한 참여자 목록 |
| `GET /api/v1/prayer-feed/{id}/hearts` | `comment`?, `before`?, `q`? | `200` `PrayerParticipantPage` | 기도제목 또는 댓글에 하트를 남긴 회원 목록/검색 |
| `PUT /api/v1/prayer-feed/{id}/reaction` | `{"type": "HEART" \| ...}` | `200` | 리액션 등록/변경 |
| `DELETE /api/v1/prayer-feed/{id}/reaction` | 없음 | `200` | 리액션 해제 |
| `PUT` · `DELETE /api/v1/prayer-feed/{id}/repost` | 없음 | `200` | 리포스트 등록 / 해제 |
| `PUT` · `DELETE /api/v1/prayer-feed/{id}/bookmark` | 없음 | `200` | 북마크(저장) 등록 / 해제 |
| `GET /api/v1/prayer-feed/{id}/comments` | `before`? | `200` `CommentPage` | 댓글·대댓글 목록 조회 |
| `POST /api/v1/prayer-feed/{id}/comments` | `{"requestId", "body", "parentId"?}` | `201` `FeedComment` | 댓글 또는 답글 작성(`commentsEnabled=false`이면 `409`) |
| `PUT` · `DELETE /api/v1/prayer-feed/{id}/comments/{commentId}/heart` | 없음 | `200` `FeedComment` | 댓글 하트 등록 / 해제 |
| `DELETE /api/v1/prayer-feed/{id}/comments/{commentId}` | 없음 | `204` | 댓글 삭제 |

---

## 6. 회원 · 팔로우 · 기도 활동 API (`/api/v1/prayer-feed`)

`PrayerFeedMemberController`가 담당한다.

| 메서드 · 경로 | 쿼리 / 본문 | 성공 응답 | 설명 |
| --- | --- | --- | --- |
| `GET /api/v1/prayer-feed/members/me` | 없음 | `200` `FeedMember` | 내 피드 프로필 조회 |
| `PUT /api/v1/prayer-feed/members/me/privacy` | `{"privateProfile": true}` | `200` `FeedMember` | 비공개 프로필 설정(비공개 계정은 추천 제외 및 `@정확한아이디` 검색만 노출) |
| `PUT /api/v1/prayer-feed/members/me/avatar` | `{"png": "<base64>"}` | `200` `FeedMember` | 내 프로필 이미지(PNG) 등록·갱신 |
| `DELETE /api/v1/prayer-feed/members/me/avatar` | 없음 | `200` `FeedMember` | 내 프로필 이미지 삭제 |
| `GET /api/v1/prayer-feed/members/{id}` | 없음 | `200` `FeedMember` | 회원 프로필 조회 |
| `GET /api/v1/prayer-feed/members/{id}/topics` | `before`? | `200` `FeedPage` | 회원이 작성한 열람 가능 기도제목 목록 |
| `GET /api/v1/prayer-feed/members/{id}/avatar` | `version` | `200` `image/png` | 회원 아바타 조회(`Cache-Control: private, max-age=900`) |
| `GET /api/v1/prayer-feed/members/recommended` | 없음 | `200` `List<FeedMember>` | 추천 회원 목록 |
| `GET /api/v1/prayer-feed/members/search` | `query` | `200` `List<FeedMember>` | 회원 검색 |
| `GET /api/v1/prayer-feed/members/{id}/connections` | `list`(`FOLLOWERS`\|`FOLLOWING`), `before`? | `200` `ConnectionPage` | 팔로워 / 팔로잉 페이지 조회 |
| `PUT` · `DELETE /api/v1/prayer-feed/members/{id}/follow` | 없음 | `200` `FeedMember` | 회원 ID 기준 팔로우 / 언팔로우 |
| `GET /api/v1/prayer-feed/following` | 없음 | `200` `List<FollowedPerson>` | 내가 팔로우한 회원 요약 목록 |
| `POST /api/v1/prayer-feed/following` | `{"nickname"}` | `204` | 닉네임 기준 팔로우 |
| `DELETE /api/v1/prayer-feed/following/{id}` | 없음 | `204` | 언팔로우 |
| `GET /api/v1/prayer-feed/activity/sharing` | 없음 | `200` | 일일 기도 목표·캘린더 공유 설정 및 수신자 조회 |
| `PUT /api/v1/prayer-feed/activity/sharing` | `{"recipients", "shareCalendar", "goal"}` | `200` | 목표 달성 알림 수신 팔로워 및 상호 캘린더 공개 여부 저장 |
| `PUT /api/v1/prayer-feed/activity/goal` | `{"minutes", "offsetMinutes"}` | `204` | 일일 기도 목표 분·시간대 오프셋 갱신 |
| `PUT /api/v1/prayer-feed/activity/goal-history` | `Map<YYYY-MM-DD, Int>` | `204` | 기기 로컬 목표 달성 이력 이전 |
| `GET /api/v1/prayer-feed/members/{id}/prayer-calendar` | 없음 | `200` | 상호 팔로우 + 캘린더 공개 허용 시 일별 기도 달성 요약·연속일수 조회(기도 제목·메모 원문은 비노출) |

---

## 7. 모임 · 초대 · 라이브 기도방 API (`/api/v1/prayer-feed`)

`PrayerFeedCommunityController`가 담당한다.

| 메서드 · 경로 | 쿼리 / 본문 | 성공 응답 | 설명 |
| --- | --- | --- | --- |
| `GET /api/v1/prayer-feed/groups` | 없음 | `200` `List<FeedGroup>` | 가입한 모임 목록 |
| `GET /api/v1/prayer-feed/groups/discover` | 없음 | `200` `List<FeedGroup>` | 탐색 가능한 공개 모임 목록 |
| `POST /api/v1/prayer-feed/groups` | `{"requestId", "name", "public", "inviteeIds"}` | `201` `FeedGroup` | 새 모임 생성 및 초기 초대 발송 |
| `POST /api/v1/prayer-feed/groups/join` | `{"inviteCode"}` | `204` | 초대코드로 모임 가입 |
| `POST /api/v1/prayer-feed/groups/{id}/membership` | 없음 | `204` | 공개 모임 바로 가입 |
| `DELETE /api/v1/prayer-feed/groups/{id}/membership` | 없음 | `204` | 모임 나가기 |
| `GET /api/v1/prayer-feed/groups/{id}/members` | 없음 | `200` `List<GroupMember>` | 모임 멤버 목록 |
| `PUT /api/v1/prayer-feed/groups/{id}/owner/{memberId}` | 없음 | `204` | 모임장 권한 위임 |
| `PUT /api/v1/prayer-feed/groups/{id}/visibility` | `{"public"}` | `204` | 모임 공개/비공개 전환 |
| `GET /api/v1/prayer-feed/groups/{id}/topics` | `before`? | `200` `FeedPage` | 모임 전용 기도제목 타임라인 |
| `GET` · `POST /api/v1/prayer-feed/groups/{id}/announcements` | `{"requestId", "body"}` (POST) | `200` / `204` | 모임 공지 목록 조회 / 모임장 공지 등록 |
| `GET /api/v1/prayer-feed/group-invitations` | `group`? | `200` | 받은 모임 초대(또는 특정 모임의 초대 현황) 조회 |
| `PUT /api/v1/prayer-feed/group-invitations/{id}` | `{"accept": true \| false}` | `204` | 모임 초대 수락 / 거절 |
| `GET /api/v1/prayer-feed/rooms` | 없음 | `200` | 참여 가능한 라이브·목표 기도방 목록 |
| `POST /api/v1/prayer-feed/rooms` | `NewPrayerRoom` | `201` | 기도방 생성(개인 게스트·모임 대상 지정 및 시작 알림 발송) |
| `GET /api/v1/prayer-feed/rooms/{id}` | 없음 | `200` | 기도방 상세 조회 |
| `PUT` · `DELETE /api/v1/prayer-feed/rooms/{id}` | `NewPrayerRoom` (PUT) | `200` / `204` | 기도방 수정 / 삭제 |
| `GET /api/v1/prayer-feed/rooms/{id}/audience` | 없음 | `200` | 기도방 초대 대상(게스트·모임) 조회 |
| `GET /api/v1/prayer-feed/rooms/{id}/participants` | 없음 | `200` | 현재 활성 라이브 참여자 수 및 목록 |
| `POST /api/v1/prayer-feed/rooms/{id}/live-invites` | `{"accountIds": [...]}` | `200` `{"invited": N}` | 진행 중인 라이브 기도방에 팔로워/멤버 초대 알림 발송 |
| `PUT` · `DELETE /api/v1/prayer-feed/rooms/{id}/presence/{session}` | `session`(UUID) | `204` | 라이브 기도방 참여 heartbeat 갱신 / 퇴장 |

---

## 8. 알림함 · 멘션 다이제스트 · Web Push API (`/api/v1/prayer-feed`)

`PrayerFeedNotificationController`가 담당한다.

| 메서드 · 경로 | 쿼리 / 본문 | 성공 응답 | 설명 |
| --- | --- | --- | --- |
| `GET /api/v1/prayer-feed/notifications` | `before`? | `200` | 알림 목록 페이지 조회(`GROUP_INVITE`, `COMMENT`, `REPLY`, `TOPIC_HEART`, `FOLLOW`, `MENTION`, `MENTION_DIGEST`, `TOPIC_TIMER_START`, `ROOM_START`, `ROOM_INVITE`, `PRAYER_GOAL`) |
| `GET /api/v1/prayer-feed/notifications/unread` | 없음 | `200` | 미읽음 알림 개수 조회 |
| `GET /api/v1/prayer-feed/notifications/{id}` | 없음 | `200` | 단건 알림 상세 조회 |
| `PUT /api/v1/prayer-feed/notifications/{id}/read` | 없음 | `204` | 단건 알림 읽음 처리 |
| `PUT /api/v1/prayer-feed/notifications/read` | 없음 | `204` | 전체 알림 읽음 처리 |
| `GET /api/v1/prayer-feed/notifications/mention-digests/{id}` | 없음 | `200` | 일일 멘션 기도 다이제스트 상세 조회 |
| `GET` · `PUT /api/v1/prayer-feed/notifications/preferences` | `NotificationPreferences` (PUT) | `200` | 알림 종류별 수신 여부 및 푸시 미리보기 모드(`FULL`\|`TITLE`\|`HIDDEN`) 설정 |
| `GET /api/v1/prayer-feed/notifications/push-key` | 없음 | `200` `{"publicKey"}` | Web Push 구독용 VAPID 공개키 조회 |
| `POST /api/v1/prayer-feed/notifications/subscription/status` | `PushRegistration` | `200` | 현재 브라우저 엔드포인트 구독 상태 확인 |
| `PUT /api/v1/prayer-feed/notifications/subscription` | `PushRegistration` | `204` | Web Push 구독 등록 |
| `PUT /api/v1/prayer-feed/notifications/subscription/keys` | `PushRegistration` | `204` | 브라우저 푸시 암호화 키 갱신 |
| `DELETE /api/v1/prayer-feed/notifications/subscription` | `PushRegistration` | `204` | Web Push 구독 해지 |
