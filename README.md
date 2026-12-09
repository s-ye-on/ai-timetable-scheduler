# Campus Planner

**자연어 기반 개인 맞춤형 일정 추천 및 Google Calendar 연동 시스템**

<kbd>Java 21</kbd> <kbd>Spring Boot 4.0.5</kbd> <kbd>React 19.3.1</kbd> <kbd>Docker Compose</kbd>

“목요일 저녁 여섯 시에 알고리즘 공부 두 시간 잡아줘.” Campus Planner는 이 문장에서 일정 조건을 추출하고, 수업과 기존 일정을 피해 배치할 수 있는 시간을 제안합니다. 사용자는 원래 요청에 맞는 시간과 대안을 비교하고, 고른 시간만 Google Calendar에 등록합니다.

[로컬 설치·실행 및 사용 방법](#로컬-실행) · [테스트와 검증](#테스트와-검증) · [배포 안내](./docs/deployment-lightsail.md)

<img src="./frontend/src/features/public-pages/assets/service-recommendations.png" width="780" alt="실제 추천 화면. 원조건 일치, 시간 변경, 날짜 변경 후보의 시간과 적합도, 추천 이유가 표시된다.">

## 해결하려는 문제

대학생이 공부·과제·약속을 잡으려면 빈 시간뿐 아니라 수업 전후 여유, 마감일, 꼭 지켜야 할 조건을 함께 확인해야 합니다. Campus Planner는 수업 시간표와 선호를 저장하고, 새 할 일을 입력할 때마다 가능한 시간을 비교할 수 있게 합니다. 분석한 할 일과 추천 이력을 다시 열어 계획을 이어갈 수도 있습니다.

| 단계 | 사용자 경험 |
| --- | --- |
| **입력·저장** | 문장으로 할 일을 입력하면 날짜·시각·소요 시간·필수 조건을 해석하고 할 일로 저장합니다. |
| **추천·비교** | 별도로 추천을 요청하면 최대 세 후보의 시간, 적합도, 추천 이유를 확인할 수 있습니다. |
| **선택·등록** | 후보를 골라 최종 등록을 요청하면 최신 일정을 다시 확인한 뒤 Google Calendar에 등록합니다. 연결 없이도 분석과 추천을 이용할 수 있습니다. |

<img src="./frontend/src/features/public-pages/assets/service-input.png" width="780" alt="실제 자연어 입력 화면. 알고리즘 공부에 필요한 날짜, 시작 시각, 소요 시간을 문장으로 입력한다.">

<img src="./frontend/src/features/public-pages/assets/service-calendar.png" width="470" alt="Google Calendar에 등록된 알고리즘 공부 일정">

## 시스템 구성

```mermaid
flowchart TD
    Browser["브라우저 · React SPA"] <-->|HTTPS| Web["web · Nginx<br/>정적 파일 제공 및 API 프록시"]
    Web -->|내부 HTTP 8080| App["app · Spring Boot<br/>인증 · 조건 검증 · 추천 · 일정 확정"]
    App <-->|JPA| DB[("파일 H2<br/>호스트 Bind Mount")]
    App -->|자연어 조건 추출| LLM["OpenAI Responses API"]
    App <-->|OAuth 토큰 교환 · FreeBusy · 이벤트 조회 및 등록| Google["Google OAuth · Calendar API"]
```

전시 배포 구성은 Lightsail의 Docker Compose에서 `web`과 단일 `app`을 실행하는 방식입니다. Nginx가 HTTPS를 처리하고 API와 OAuth 콜백을 내부 Spring Boot로 전달합니다. 로컬 개발에서는 Vite가 API를 프록시하고 Spring Boot가 로컬 파일 H2에 연결합니다. [Compose 설정](./compose.yaml) · [HTTPS 설정](./compose.https.yaml) · [Nginx 라우팅](./deploy/nginx/routes.conf) · [Vite 프록시](./frontend/vite.config.ts)

| 영역 | 기술 |
| --- | --- |
| Backend | Java 21, Spring Boot 4.0.5, Spring Security, JJWT 0.11.5 |
| Frontend | React 19.3.1, TypeScript 7.0.2, Vite 8.3.5 |
| Database | Spring Data JPA, Hibernate, 파일 기반 H2 |
| External APIs | OpenAI Responses API와 Structured Outputs, Google Calendar API v3와 OAuth 2.0 |
| Deployment | Docker Compose, Nginx, AWS Lightsail, HTTPS |

버전 기준은 [Gradle 설정](./build.gradle)과 [프론트엔드 잠금 파일](./frontend/package-lock.json)입니다. OpenAI 기본 모델은 [운영 프로파일](./src/main/resources/application-prod.yaml)의 `gpt-6-luna`이며, `OPENAI_MODEL` 환경변수로 변경할 수 있습니다.

## 핵심 백엔드 구현

### 자연어 해석과 추천 계산을 분리

`POST /tasks/natural-language`는 OpenAI Structured Outputs로 활동명, 날짜, 시작 시각, 소요 시간, 필수·선호 여부를 추출합니다. Java는 응답 형식과 조건을 검증하고, 요청을 받은 시점의 `Asia/Seoul` 기준으로 상대 날짜와 시각을 정규화합니다. 모순되거나 지원 범위를 벗어난 조건은 확인 또는 재입력을 요청합니다. 검증을 통과하면 조건과 입력 원문을 할 일에 저장하고, 추천은 별도 API에서 계산합니다. 제목에는 과목명·작업 대상·약속 상대 등 사용자가 명시한 핵심 문맥을 보존하고, 원문에 없는 정보는 추가하지 않도록 프롬프트에 지시합니다. [OpenAI 클라이언트](./src/main/java/me/timetablescheduler/domain/llm/external/OpenAiClient.java) · [응답 검증](./src/main/java/me/timetablescheduler/domain/llm/service/LlmParsingService.java) · [시간 정규화](./src/main/java/me/timetablescheduler/domain/llm/service/LlmTemporalNormalizer.java)

### 필수 조건으로 거르고 선호 조건으로 순위를 계산

1. 탐색 기간과 가용 시간 안에서 30분 간격으로 시작 후보를 만들고, `19:10`처럼 명시한 시작 시각도 후보에 넣습니다.
2. 지난 시각, 소요 시간, 필수 날짜·시각, 허용 기간, 마감을 검사합니다. 수업·확정 일정·연결된 Google Calendar의 점유 구간에 최소 여유 시간을 더해 충돌 후보를 제외합니다.
3. 남은 후보를 점수화하고, 가능한 경우 원조건에 맞는 대표 후보와 시간이 겹치지 않는 대안을 최대 세 개 선정합니다. 최종 표시 순서는 원점수순입니다.

원점수는 **기본 50 + 선호 시간대 최대 30 + 마감 성향 최대 20 + 중요도 최대 30 + 일정 밀도 최대 10**입니다. 선호 시간대에 전체 일정이 들어가고, 기준일 다음 날의 보통 중요도 할 일이며, 마감·밀도 가점이 없는 후보라면 `50 + 30 + 0 + 13 + 0 = 93점`입니다. 순위에는 Java 원점수를 사용하고, 화면의 추천 적합도만 원점수를 이론적 최대 140점으로 나눈 뒤 100을 곱해 표시합니다. 이 예에서는 `93 ÷ 140 × 100 ≈ 66.4점`입니다. 적합도는 일정 후보를 비교하는 점수이며, 일정 성공 확률과 AI 모델의 정확도는 별도의 지표입니다. [후보 생성·점수 계산](./src/main/java/me/timetablescheduler/domain/recommendation/policy/RecommendationPolicy.java) · [중요도 점수](./src/main/java/me/timetablescheduler/domain/task/type/TaskPriority.java) · [후보 선정](./src/main/java/me/timetablescheduler/domain/recommendation/service/RecommendationService.java) · [표시 점수 테스트](./frontend/src/features/tasks/api/task-planning.api.test.ts)

### 같은 사용자의 확정 요청을 직렬화

추천을 만든 뒤 수업이나 일정이 바뀔 수 있습니다. 두 요청이 같은 빈 시간으로 판단하면 서로 다른 할 일도 겹쳐 확정될 수 있습니다. 그래서 확정 트랜잭션에서 사용자 행에 `PESSIMISTIC_WRITE` 잠금을 걸고, 최신 수업·선호·확정 일정·Calendar 점유 구간을 다시 확인합니다. 검증을 통과한 후보의 예약 ID와 확정 시간을 함께 저장합니다. 이 잠금이 조정하는 범위는 Campus Planner의 같은 사용자 요청입니다.

H2 통합 테스트에서 같은 후보를 동시에 선택하는 경우와 서로 다른 할 일이 같은 시간에 경쟁하는 경우를 재현해, 이벤트 생성이 한 번만 일어나는지 검증했습니다. [사용자 잠금](./src/main/java/me/timetablescheduler/domain/user/UserRepository.java) · [확정 통합 테스트](./src/test/java/me/timetablescheduler/domain/recommendation/service/RecommendationSelectionIntegrationTest.java)

### Google Calendar의 등록 결과가 불명확할 때 복구

Google이 이벤트를 만든 뒤 응답이 유실되거나, 등록 성공 직후 로컬 DB 커밋이 실패할 수 있습니다. 이를 대비해 **이벤트를 생성하기 전에 예약 ID를 저장하고 커밋**합니다. 두 번째 트랜잭션은 같은 사용자 잠금을 다시 잡고, 예약 ID로 이벤트를 조회합니다. 이벤트가 있으면 내용과 동기화 표식을 대조하고, 부재가 확인되면 최신 충돌 검사를 통과한 뒤 같은 ID로 생성을 요청합니다.

```mermaid
sequenceDiagram
    participant UI as 사용자 화면
    participant App as Spring Boot
    participant DB as H2
    participant G as Google Calendar

    UI->>App: 후보 확정 요청
    App->>DB: 트랜잭션 1 · 사용자 잠금 · 현재 상태 조회
    App->>G: 새 확정이면 FreeBusy 재조회
    App->>DB: 예약 ID와 확정 일정 저장 후 커밋
    App->>DB: 트랜잭션 2 · 사용자 잠금 · 상태 재조회
    App->>G: 예약 ID로 이벤트 조회
    alt 기존 이벤트가 일치함
        App->>DB: SYNCED
    else 이벤트 부재 확인
        App->>G: 최신 충돌 검사 후 동일 ID로 생성 요청
        alt 생성 결과 확인
            App->>DB: SYNCED
        else 생성 오류 또는 응답 유실
            App->>G: 동일 ID로 다시 조회
            App->>DB: 일치하면 SYNCED, 아니면 SYNC_FAILED
        end
    else 조회 실패 또는 기존 이벤트 불일치
        App->>DB: SYNC_FAILED
    end
    App->>DB: 동기화 결과 커밋
    App-->>UI: 동기화 상태와 재시도 가능 여부
```

도식은 첫 트랜잭션을 통과한 새 확정의 조회·생성 흐름입니다. 두 번째 충돌 검사에서 후보가 거절되면 오류를 반환하고 두 번째 트랜잭션을 롤백합니다. 두 번째 커밋이 실패한 경우에도 첫 트랜잭션에서 저장한 예약 ID는 남습니다. UI는 서버가 복구 가능하다고 표시한 `SELECTED`·`SYNC_FAILED` 후보에 같은 확정 API로 재시도를 제공합니다. 이미 `SYNCED`인 요청에는 저장된 결과를 반환합니다. 응답 유실·DB 커밋 실패·동시 요청은 Google API 대역과 H2를 사용해 검증했습니다. [동기화 상태 전이](./src/main/java/me/timetablescheduler/domain/recommendation/Recommendation.java) · [이벤트 ID와 조회 검증](./src/main/java/me/timetablescheduler/domain/calendar/external/GoogleCalendarClient.java) · [실패 복구 통합 테스트](./src/test/java/me/timetablescheduler/domain/calendar/external/GoogleCalendarSyncIntegrationTest.java)

### 인증과 데이터 보존

Spring Security는 보호 API에서 JWT를 검증합니다. 갱신할 때 refresh token을 교체하고, 로그아웃 시 저장된 refresh token을 폐기합니다. Google 연동은 별도 OAuth 흐름이며, 요청 사용자에 묶인 5분짜리 일회성 `state`를 콜백에서 검증하고 소비합니다. [인증·OAuth 설계](./docs/auth-security.md)

운영 H2 파일은 호스트 디렉터리에 보존해 컨테이너를 교체해도 같은 파일을 사용하도록 구성했습니다. 최초 생성은 별도 절차로 처리하고, 정상 기동은 `IFEXISTS=TRUE`로 기존 DB 파일을 요구합니다. 비파괴 초기화 SQL과 `ddl-auto=validate`로 스키마 호환성을 확인합니다. [H2 보존·재시작 검증](./docs/database-persistence.md) · [배포 및 백업 절차](./docs/deployment-lightsail.md)

## 문제 해결 기록

동시 확정과 등록 응답 유실은 위에서 설명한 것처럼 각각 **DB 내부 경쟁**과 **외부 API 호출 사이의 실패**로 다뤘습니다. 그 밖에 아래 결함을 재현하고 수정했습니다.

| 문제와 원인 | 수정 및 검증 |
| --- | --- |
| 당일의 지난 시각이 추천되고, ASAP 가점이 마감일에 가까울수록 높아짐 | 현재 시각보다 늦은 후보만 남기고, ASAP은 오늘부터 후보일까지 지난 일수를 차감하도록 수정. 과거 시각·가점 방향 경계 테스트를 추가했습니다. [정책 테스트](./src/test/java/me/timetablescheduler/domain/recommendation/policy/RecommendationPolicyTest.java) · `a320cd4` |
| 가까운 시간에 추천이 몰리고 30분 간격 밖의 정확 시각이 누락됨 | 정확 시각 후보와 원조건·변경 대안 구분을 도입. 고정 입력으로 후보·순위·제외 조건을 검증했습니다. [추천 개선 기록](./docs/t09-recommendation-quality.md) · `c89ead6` |
| LLM이 선호 시각을 필수로 해석하거나 활동명을 놓침 | 시간 언급과 필수 여부의 규칙을 분리하고 대조 예시를 추가. 동일한 Golden v1 문장으로 전후를 비교했습니다. [평가 보관본](./docs/llm-evaluation/results/2026-10-20/README.md) · `39c27e9` |
| 파일 DB 재기동에서 기존 데이터가 초기화될 수 있음 | Hibernate 자동 생성 대신 비파괴 SQL 초기화와 스키마 검증을 사용. 임시 파일 DB에 데이터를 저장한 뒤 재시작해 값과 식별자를 비교했습니다. [재시작 통합 테스트](./src/test/java/me/timetablescheduler/config/DatabasePersistenceIntegrationTest.java) · `14a7ea3` |

## 테스트와 검증

- **백엔드**는 후보 생성·시간 경계 단위 테스트, H2 기반 트랜잭션·동시성 통합 테스트, Google·OpenAI 대역을 사용한 오류·복구 테스트로 검증합니다.
- **프론트엔드**는 Vitest와 Testing Library로 로그인, 일정 등록·실패 복구, 공개 페이지와 주요 화면 흐름을 검증합니다. [등록 흐름 테스트](./frontend/src/app/components/planner-registration-flow.test.tsx) · [공개 페이지 테스트](./frontend/src/app/components/public-pages-flow.test.tsx)
- **2026-11-07 검증 기록**은 Gradle **605개**, React **279개** 통과입니다. README 작성 전 공개 페이지 변경 검증(`5e478bc`)의 결과입니다.

### 자연어 해석 평가

**2026-10-20의 프롬프트 개선 평가 기록**입니다. 고정된 기준 시각에서 당시 모델인 `gpt-4o-mini`로 Golden Dataset v1의 한국어 일정 요청 40문장을 프롬프트 개선 전후 각각 1회 평가했습니다. 원본 응답과 Java 정규화·검증 결과를 따로 채점했습니다. 현재 기본 모델인 `gpt-6-luna`의 평가 수치는 아닙니다.

| 문장 단위 전체 일치 | 개선 전 | 개선 후 |
| --- | ---: | ---: |
| LLM 원본 | 1/40 (2.5%) | 20/40 (50.0%) |
| Java 정규화·검증 후 | 9/40 (22.5%) | 33/40 (82.5%) |

평가 범위는 해당 40문장의 기대 결과 일치 여부로 한정됩니다. 실서비스 전반의 정확도와 추천 성공률은 별도의 지표입니다. 일반 테스트와 실제 API 평가는 별도 Gradle 태스크로 실행합니다. [측정 조건·원본 보관 범위](./docs/llm-evaluation/results/2026-10-20/README.md) · [평가 Runner](./docs/llm-evaluation-runner.md)

## 로컬 실행

아래 명령은 macOS·Linux·WSL의 Bash/Zsh 기준입니다. **JDK 21, Node.js 22.12 이상과 npm, Git**을 먼저 설치합니다. 아래 개발용 키 생성 예시에는 OpenSSL도 사용합니다. Gradle은 저장소의 Wrapper를 사용하므로 별도 설치하지 않아도 됩니다. 로컬 실행에는 Docker나 별도 DB 서버가 필요하지 않습니다.

### 1. 저장소 받기 및 환경 확인

```bash
git clone https://github.com/s-ye-on/ai-timetable-scheduler.git timetable-scheduler
cd timetable-scheduler
java -version
node --version
npm --version
```

이후 명령은 모두 프로젝트 루트에서 실행합니다. `java -version`이 21인지 확인하고, 다른 버전이면 `JAVA_HOME`과 실행 경로를 JDK 21로 맞춥니다.

### 2. 로컬 설정 준비

새 체크아웃에서는 Git에서 제외하는 `src/main/resources/application.properties`를 아래 예시로 작성합니다. 기존 로컬 설정이 있으면 덮어쓰지 말고 필요한 항목만 확인합니다.

```properties
spring.config.import=classpath:database.properties
app.jwt.secret=${APP_JWT_SECRET}

openai.api-key=${OPENAI_API_KEY:}
openai.model=${OPENAI_MODEL:gpt-6-luna}

google.calendar.client-id=${GOOGLE_CALENDAR_CLIENT_ID:}
google.calendar.client-secret=${GOOGLE_CLIENT_SECRET:}
google.calendar.redirect-uri=${GOOGLE_CALENDAR_REDIRECT_URI:}
google.calendar.scope=https://www.googleapis.com/auth/calendar
google.calendar.application-name=Campus Planner
google.calendar.time-zone=Asia/Seoul
```

| 환경변수 | 필요한 기능 및 설정 |
| --- | --- |
| `APP_JWT_SECRET` | 백엔드 실행에 필수. 무작위 개발용 키를 사용하며 최소 32바이트가 필요합니다. |
| `OPENAI_API_KEY` | 자연어 분석에 필요. API 사용 권한과 과금 설정이 있는 키를 사용합니다. |
| `OPENAI_MODEL` | 선택 사항. 생략하면 `gpt-6-luna`를 사용하며, 사용하는 API 계정에서 해당 모델에 접근할 수 있어야 합니다. |
| `GOOGLE_CALENDAR_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | Google Calendar 연결에 필요. 같은 OAuth 클라이언트의 ID와 Secret을 사용합니다. |
| `GOOGLE_CALENDAR_REDIRECT_URI` | Google 연결 시 `http://127.0.0.1:5173/api/calendar/oauth/callback`으로 설정하고 Google Cloud의 승인된 리디렉션 URI에도 동일하게 등록합니다. |

환경변수는 **백엔드를 실행하는 터미널 또는 IDE 실행 구성**에 넣습니다. 루트 `.env`에 작성하는 것만으로 `./gradlew bootRun`에 자동 전달되지는 않습니다. 실제 키는 Git이나 프론트엔드 `VITE_` 변수에 넣지 않습니다. [인증·OAuth 설정 안내](./docs/auth-security.md)

### 3. 백엔드 실행

새 로컬 환경에서는 다음 명령으로 개발용 JWT 키를 생성하고 실행할 수 있습니다. 이미 키를 설정했다면 생성 줄은 생략합니다. OpenAI·Google 환경변수도 사용할 기능에 맞게 같은 실행 환경에 설정합니다.

```bash
export APP_JWT_SECRET="$(openssl rand -hex 32)"
./gradlew bootRun
```

백엔드는 기본 `8080` 포트에서 실행됩니다. 프로젝트 루트에서 시작하면 `data/timetable-scheduler.mv.db`에 신규 스키마를 준비하거나 기존 스키마를 검증합니다. 기존 DB 파일은 삭제하지 마세요. JWT 키를 새로 만들면 기존 로그인 토큰은 사용할 수 없으므로 다시 로그인해야 합니다. [공유 DB 설정](./src/main/resources/database.properties)

### 4. 프론트엔드 실행 및 접속

다른 터미널에서 같은 프로젝트 루트로 이동한 뒤 실행합니다.

```bash
npm --prefix frontend ci
npm --prefix frontend run dev
```

| 주소 | 역할 |
| --- | --- |
| `http://127.0.0.1:5173/` | React 서비스 화면. 비로그인 상태에서는 소개 페이지, 로그인 상태에서는 홈으로 진입합니다. |
| `http://127.0.0.1:5173/about` | 로그인 없이 볼 수 있는 서비스 소개입니다. |
| `http://127.0.0.1:5173/privacy` | 로그인 없이 볼 수 있는 개인정보처리방침입니다. |
| `http://127.0.0.1:8080` | Spring Boot API 서버. React 화면은 5173에서 이용합니다. |

Vite가 API 요청을 `127.0.0.1:8080`으로 전달합니다. OAuth 연결을 포함한 로컬 사용에서는 `localhost`와 `127.0.0.1`을 섞지 말고 위 주소로 통일합니다. 5173 포트가 사용 중이면 Vite가 종료되므로 기존 프로세스를 확인하세요. 두 서버는 각각 실행한 터미널에서 `Ctrl+C`로 종료합니다.

### 5. 서비스 사용

1. **회원가입·로그인:** 가입 후 자동 로그인되며 수업·선호·Calendar 온보딩은 건너뛸 수 있습니다.
2. **수업·선호 설정:** 실제 수업 시간과 선호 시간대, 최소 여유 시간을 등록합니다.
3. **할 일 분석·저장:** 일정 추천 화면에서 자연어를 입력하고 AI 분석을 실행합니다. 저장한 할 일은 나중에 다시 열 수 있습니다.
4. **추천·비교:** 별도로 추천을 요청하고 최대 세 후보의 시간·적합도·이유를 비교합니다.
5. **선택·등록:** 후보 선택만으로 등록되지 않습니다. Google Calendar를 연결하고 최종 등록 버튼을 눌러야 등록을 요청합니다.

공개 페이지는 프론트엔드만으로 확인할 수 있습니다. 회원가입·로그인·시간표·선호 설정에는 로컬 백엔드가 필요하지만 외부 API 키는 필요하지 않습니다. 자연어 분석에는 OpenAI 키가 필요하며, Google Calendar를 연결하지 않아도 분석과 추천은 가능합니다. 연결된 Calendar의 조회가 실패한 경우에는 일정을 비어 있다고 간주하지 않고 오류를 안내합니다.

일반 회귀 테스트는 외부 API 자격 증명 없이 실행합니다. 실제 OpenAI 평가 실행 방법은 별도의 [Evaluation Runner 문서](./docs/llm-evaluation-runner.md)를 참고하세요.

```bash
./gradlew test
npm --prefix frontend test
```

## 저장소 길잡이

| 위치 | 책임 |
| --- | --- |
| [`auth/`](./src/main/java/me/timetablescheduler/auth) · [`config/`](./src/main/java/me/timetablescheduler/config) | 사용자 인증, JWT, Spring 설정 |
| [`domain/llm/`](./src/main/java/me/timetablescheduler/domain/llm) · [`domain/task/`](./src/main/java/me/timetablescheduler/domain/task) | 자연어 해석, 검증, 할 일 저장 |
| [`domain/recommendation/`](./src/main/java/me/timetablescheduler/domain/recommendation) · [`domain/calendar/`](./src/main/java/me/timetablescheduler/domain/calendar) | 추천 정책, 확정, Calendar 연동과 복구 |
| [`domain/timetable/`](./src/main/java/me/timetablescheduler/domain/timetable) · [`domain/preference/`](./src/main/java/me/timetablescheduler/domain/preference) | 수업 시간표와 개인 선호 설정 |
| [`frontend/`](./frontend) · [`docs/`](./docs) | React 화면, 설계 결정, 검증 기록 |
