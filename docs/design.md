# naite 설계 문서

- 상태: 승인 (2026-12-26). 저장 구조는 독립 검토 1회 반영
- 저작권자: colamong (개인) · 라이선스: Apache-2.0
- 이 문서는 설계만 다룬다. 구현 순서는 승인 뒤 `docs/plans/`에 쓴다.

## 1. 한 줄 정의

**Google Docs 같은 버전 기록을 내 PostgreSQL에 붙이는 Java 라이브러리.** 의존성 하나로 저장·비교·복원·보관 정리까지 한다.

속은 역방향 델타 저장소다. 그래서 이력이 작고, 오래된 버전을 지워도 남은 버전을 다시 쓰지 않는다. 나이테는 가장 바깥이 최신이고 안쪽에 과거가 남는다. 저장 구조가 같은 모양이다.

## 2. 누구를 이기나

쓰는 사람은 문서·프롬프트·설정·위키 같은 **텍스트**를 저장하는 Java 서버 개발자다. 지금은 아래 넷 중 하나를 고른다. 2026-12-26에 공식 문서와 이슈로 확인했다.

| 지금 쓰는 것 | 강점 | 텍스트 버전 기록에서 막히는 곳 | naite가 이기는 방법 |
|---|---|---|---|
| **직접 만든 스냅숏 표** | 가장 단순함 | 버전마다 전체 복사. 비교·정리를 직접 만듦 | 같은 수준의 간단함, 훨씬 작은 크기 |
| **JaVers** | 두 단계로 시작, 여러 DB | 바뀐 객체를 통째로 저장. 압축 요청이 2020년부터 열려 있음. 데이터 삭제는 관리자가 "공식 지원하지 않는다"고 답함 | 보관 정책 내장, 줄 단위 비교, 작은 크기 |
| **Hibernate Envers** | JPA에 자연스러움 | ORM 8.0부터 deprecated. 바뀐 행 전체 복사 | Hibernate 없이 동작 |
| **SaaS** (Liveblocks, Tiptap) | 편집기, 동시 편집, 운영 대행 | Liveblocks 이력은 무료 24시간, Pro 30일, Team 90일. Tiptap은 버전 비교가 월 179달러 Team부터. 자체 설치는 둘 다 Enterprise | 보관 기간을 내가 정함. 비교 포함. 데이터가 내 DB에 있음 |

pg-xpatch는 크기에서 가장 강한 상대다. 하지만 C 확장이라 관리형 DB에 설치하기 어렵고, 옛 버전을 지우면 그 뒤 버전도 지워진다.

**이기지 못하는 곳도 적는다.** 아래가 필요하면 다른 제품을 쓰라고 README에 쓴다.

| 필요한 것 | 권하는 것 |
|---|---|
| 여러 명이 동시에 편집, 편집기 화면 | Liveblocks, Tiptap |
| 객체 그래프 감사, 필드별 변경 조회 | JaVers |
| MySQL·Oracle·MongoDB | JaVers (naite v0.1은 PostgreSQL만) |

**수요는 아직 확인하지 못했다.** 숫자로 이겨도 쓰고 싶다는 증거는 아니다. 10.1절의 15번으로 확인한다.

## 3. 목표와 목표가 아닌 것

| 목표 | 목표가 아님 |
|---|---|
| 5분 안에 저장·비교·복원까지 해 보기 | HTTP 서버, 호스팅 서비스 |
| 널리 쓰이는 도구와 같은 일로 겨뤄 이기기 | 모든 용도에서 이기기 |
| 오래된 쪽 삭제를 행 삭제만으로 끝내기 | 중간 버전 삭제(rebase) |
| 수치를 누구나 명령 하나로 재현 | 새 델타 알고리즘 |

**실패로 보는 경우:** 상대를 일부러 불리하게 설정해 이긴 경우. 10.3절의 비교 규칙으로 막는다.

## 4. 검토한 방식

크기는 공개 문서 이력 8개(10.2절의 1~8번)를 `git`과 `zstd` CLI로 잰 값이다. 100%는 버전마다 묶음 전체를 zstd로 압축해 저장한 크기다. PostgreSQL에서 잰 값이 아니다. 버전당 부가 비용을 150B로 가정했고, 죽은 행과 5.3절의 전문 행은 넣지 않았다.

| 방식 | 크기 | 장점 | 단점 | 판정 |
|---|---|---|---|---|
| **A. 최신은 전문, 과거는 역방향 델타** | 1.5~13.9% | 최신 읽기에 델타가 없다. 옛 버전은 행 삭제로 끝난다 | 쓸 때 최신 행을 갱신해 죽은 행이 생긴다 | **채택** |
| B. 순방향 델타 + 체크포인트 | A와 비슷할 것으로 추정 | 추가만 한다 | 최신 읽기가 느리다. 구간이 다 만료돼야 지울 수 있다 | 기각 |
| C. 바뀐 문서만 압축 | 4.7~115% | 가장 단순하다 | 자주 바뀌는 작은 문서에서 이득이 없다 | 기각 |

사용자가 정한 것: 방식 A, 이름, 합격선 1~10, 널리 쓰이는 SaaS·오픈소스를 이길 것, Apache-2.0, Maven Central. 아래 상세는 설계자의 제안이다.

## 5. 저장 구조

### 5.1 표 세 개

```sql
CREATE TABLE naite_bundle (
  id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  name            TEXT        NOT NULL UNIQUE,
  head_version    BIGINT      NOT NULL,
  head_created_at TIMESTAMPTZ NOT NULL,
  head_hash       BYTEA       NOT NULL,
  head_author     TEXT,
  head_message    TEXT,
  next_doc_id     INTEGER     NOT NULL,
  undo_count      INTEGER     NOT NULL,  -- 마지막 전문 행 뒤에 넣은 델타 행 수
  undo_bytes      BIGINT      NOT NULL   -- 그 행들의 payload 크기 합. 정리로 지워도 줄이지 않음
);

CREATE TABLE naite_head (                -- 최신 버전의 문서. 문서당 한 행
  bundle_id    BIGINT  NOT NULL REFERENCES naite_bundle (id) ON DELETE CASCADE,
  doc_id       INTEGER NOT NULL,
  doc_key      TEXT    NOT NULL,
  content_hash BYTEA   NOT NULL,
  content_size INTEGER NOT NULL,         -- 압축 전 바이트 수
  content      BYTEA   NOT NULL,         -- zstd
  PRIMARY KEY (bundle_id, doc_id)
);

CREATE TABLE naite_history (             -- 지난 버전. 버전당 한 행
  bundle_id  BIGINT      NOT NULL REFERENCES naite_bundle (id) ON DELETE CASCADE,
  version    BIGINT      NOT NULL,
  created_at TIMESTAMPTZ NOT NULL,
  state_hash BYTEA       NOT NULL,
  author     TEXT,
  message    TEXT,
  keyframe   BOOLEAN     NOT NULL,
  payload    BYTEA       NOT NULL,
  PRIMARY KEY (bundle_id, version)
);

ALTER TABLE naite_head    ALTER COLUMN content SET STORAGE EXTERNAL;
ALTER TABLE naite_history ALTER COLUMN payload SET STORAGE EXTERNAL;
```

- **`naite_history`의 행 v는 버전 v+1에서 v를 되살리는 정보다.** v+1을 저장하는 순간 한 번만 삽입하고 다시 고치지 않는다.
- 최신 버전의 시각, 해시, 작성자, 설명은 `naite_bundle`에 있다. 새 버전이 오면 그 값이 `naite_history`로 옮겨 간다.
- 최신 문서를 문서당 한 행으로 두는 이유는 죽은 행을 줄이기 위해서다. 묶음을 한 행에 두면 문서 하나만 바뀌어도 전체를 다시 쓴다.
- 과거를 버전당 한 행으로 두는 이유는 부가 비용이다. 델타 하나의 중앙값은 32~69B라 행 부가 비용보다 작다.
- 이미 압축한 값이므로 `STORAGE EXTERNAL`로 이중 압축을 막는다.

### 5.2 payload 형식

첫 바이트는 형식 번호(1)다. 뒤에 항목 수와 항목이 이어진다. 정수는 가변 길이로 쓴다.

| 항목 | 뜻 | 담는 것 |
|---|---|---|
| `DELTA` | v와 v+1에 다 있고 내용이 다름 | 문서 번호, 원래 크기, v+1의 내용을 사전으로 쓴 zstd 프레임 |
| `FULL` | v에만 있음. 또는 델타가 전문보다 크거나 같음 | 문서 번호, 키, 원래 크기, 사전 없는 zstd 프레임 |
| `ABSENT` | v+1에만 있음 | 문서 번호 |

- **문서 번호를 쓰는 이유:** 키를 매번 적으면 작은 묶음에서 델타만큼 자리를 차지한다. 번호는 묶음 안에서 늘기만 하고 다시 쓰지 않는다. 지웠다 다시 만든 키는 새 번호를 받는다.
- `keyframe = true`인 행은 v의 모든 문서를 `FULL`로 담는다. v+1이 없어도 읽을 수 있다.
- 델타는 `zstd-jni`의 `ZstdDictContentType.RAW_CONTENT`로 만든다. 사전을 항상 문서 내용으로만 해석하게 하려는 것이다. 이 기능은 1.5.7-26부터 있으므로 최소 버전을 고정한다.
- 압축 창은 옛 내용과 새 내용을 합친 크기를 덮게 잡는다.
- **`hashLog`도 문서 크기에 맞춰 키운다.** zstd는 사전이 `2^(hashLog+3)`바이트와 `2^(chainLog+1)`바이트 중 큰 쪽을 넘으면 뒤쪽만 색인한다. 수준 3에서는 1MiB다. 그대로 두면 4MB 문서의 앞쪽 한 줄을 고친 델타가 약 1.3MB가 된다(검토 때 실측). 키우면 약 400B다.
- 압축 수준은 3에서 시작하고 벤치마크로 정한다.
- 압축·해제 객체는 호출마다 만들고 스레드 사이에 나누지 않는다.

### 5.3 전문 행(keyframe) 간격

행 v를 넣을 때 아래 중 하나면 전문 행으로 만든다.

1. 마지막 전문 행 뒤에 쌓인 델타 행이 128개다.
2. 쌓인 payload 합이 현재 최신 문서의 압축 크기 합을 넘었다.

읽을 때 가져오는 행 수와 바이트를 둘 다 묶어 두려는 규칙이다. 128은 시작값이고 벤치마크로 정한다. 전문 행을 만드는 쓰기는 최신 문서를 모두 읽으므로 그때만 느리다. 이미 압축된 `naite_head.content`를 옮겨 담아 다시 압축하지 않는다. 다만 **풀어서 문서 해시를 확인한 뒤 옮긴다.** 확인하지 않으면 깨진 내용이 전문 행으로 퍼진다.

### 5.4 해시

- 문서 해시는 UTF-8 바이트의 SHA-256이다.
- 상태 해시는 키 순서(UTF-8 바이트순)로 정렬한 `키 길이, 키, 문서 해시`를 이어 붙인 값의 SHA-256이다. 바뀌지 않은 문서의 내용을 읽지 않고 계산할 수 있다.

## 6. 동작

### 6.1 저장

1. 묶음 행을 `SELECT … FOR UPDATE`로 잠그고 `head_version`을 기대 버전과 비교한다. 다르면 아무것도 쓰지 않고 충돌을 알린다.
2. **별도 문장으로** 최신 문서의 번호·키·해시를 읽는다. 잠금과 한 문장으로 합치면 잠금을 기다리기 전의 문서를 볼 수 있다.
3. 해시로 바뀐 문서를 찾고, 그 문서의 옛 내용만 읽어 해시를 확인한다.
4. 되돌리는 델타를 만들고 **곧바로 풀어서 옛 내용과 같은지 확인한다.** 다르면 저장을 멈춘다. 옛 내용은 이 순간이 지나면 델타로만 남기 때문이다.
5. `naite_history`에 한 행을 넣고, 바뀐 `naite_head` 행과 `naite_bundle` 행을 고친다.

- 새 묶음은 기대 버전 0으로 저장한다. `INSERT … ON CONFLICT DO NOTHING`이 0행이면 충돌이다.
- 버전 번호는 묶음마다 1부터 1씩 늘어난다.
- 내용이 최신과 같아도 새 버전을 만든다. 호출 한 번이 버전 하나다.
- 저장 시각은 주입한 `Clock`에서 얻고 마이크로초로 자른다. 직전 버전보다 이르면 직전 시각을 쓴다. 그래서 버전 순서와 시각 순서가 어긋나지 않는다.
- **격리 수준:** `READ COMMITTED`와 `REPEATABLE READ`를 지원한다. `SERIALIZABLE` 연결로 저장·정리하면 `IllegalStateException`이다. 다른 작업과의 의존성만으로도 실패할 수 있어 버전 충돌과 구별되지 않기 때문이다.
- `REPEATABLE READ`에서 묶음 행을 잠그거나 처음 넣다가 SQLSTATE `40001`이 나면 버전 충돌로 알린다. 호출자는 트랜잭션을 되돌려야 한다. 그 밖의 자리에서 난 `40001`은 `StorageException`이다.

### 6.2 읽기

1. 버전 X 이상에서 가장 가까운 전문 행 K를 찾는다. 없으면 최신 문서에서 시작한다.
2. K(또는 최신)의 상태에 행 K-1부터 X까지 차례로 적용한다.
3. 상태 해시를 다시 계산해 저장된 값과 비교한다. 다르면 손상 예외를 던진다.

**SQL 한 문장으로 가져온다.** 기본 격리 수준에서는 문장마다 보는 시점이 다르다. 최신 문서와 과거 행을 따로 읽으면 그사이 저장된 버전 때문에 짝이 맞지 않는다.

### 6.3 목록, 비교, 복원

- 최신 읽기는 버전 번호와 내용을 한 번에 돌려준다. 번호를 따로 물은 뒤 읽으면 그사이 버전이 바뀔 수 있다.
- 목록은 버전 번호, 저장 시각, 작성자, 설명을 최신부터 돌려준다. 개수와 시작 버전을 정해 나눠 읽을 수 있다.
- 비교는 두 버전을 각각 읽어 키마다 추가·삭제·변경을 가린다. 변경에는 양쪽 본문과 줄 단위 차이가 들어간다. unified diff 문자열로도 뽑을 수 있다. 줄 비교는 `java-diff-utils`(Apache-2.0)에 맡긴다.
- 복원은 옛 버전의 내용으로 **새 버전을 만든다.** 이력을 되감지 않으므로 복원도 다시 되돌릴 수 있다. 저장과 같은 충돌 검사를 한다.

### 6.4 보관 정리

- 정책은 최근 N개와 최대 기간이다. 둘 중 하나라도 벗어난 버전을 지운다. 둘 다 주지 않은 정책은 만들 수 없다.
- 기간은 버전의 저장 시각부터 잰다. 최신 버전은 어떤 정책에서도 지우지 않는다.
- 지우는 대상은 항상 가장 오래된 쪽의 연속 구간이다. 시각 순서가 버전 순서와 같기 때문이다(6.1).
- **`naite_history`의 행 삭제가 전부다.** 버전 X를 읽는 데는 X 이상의 행만 필요하므로, 더 오래된 행을 지워도 남은 버전은 영향을 받지 않는다. 지운 버전을 되살릴 델타도 함께 사라진다.
- 묶음 행을 잠그고 지운다. 직접 부르거나, 만들 때 정책을 주면 저장과 같은 트랜잭션에서 자동으로 돈다. 저장이 없는 묶음의 기간 만료는 자동으로 정리되지 않으므로 직접 불러야 한다.

### 6.5 내용을 모두 지우기

전용 동작은 두지 않는다. 빈 상태를 저장하고 `keepLast(1)`로 정리하면 문서와 이력이 모두 지워진다. 묶음 이름과 버전 번호만 남는다.

- 묶음 행을 지우지 않으므로 버전 번호가 1로 돌아가지 않는다. 번호가 다시 쓰이면, 삭제 전 버전 3을 읽은 호출자가 새로 만든 묶음의 버전 3을 덮어쓸 수 있다.
- 이름이 남으므로 묶음 이름에 개인정보를 넣지 말라고 문서에 적는다.

### 6.6 기존 스냅숏 옮기기

가져오기 기능은 두지 않는다. 옛 시각을 돌려주는 `Clock`으로 만든 `Naite`에 오래된 것부터 `save`하면 된다. 버전 번호는 1부터 새로 매긴다.

## 7. 공개 API

```java
// Spring Boot: 의존성 하나를 넣으면 Naite 빈과 표가 준비된다
long v1 = naite.save("user-42", 0, Map.of("a.md", "처음", "b.md", "그대로"));
long v2 = naite.save("user-42", v1, Changes.builder().put("a.md", "수정").remove("b.md").build(),
                     Commit.by("minseok").message("a 수정"));

Optional<Snapshot>  latest   = naite.latest("user-42");        // 번호, 저장 시각, 문서
Snapshot            old      = naite.read("user-42", v1);
List<VersionInfo>   versions = naite.versions("user-42");      // 번호, 시각, 작성자, 설명
BundleDiff          diff     = naite.diff("user-42", v1, v2);  // Added · Removed · Modified(줄 단위)
long                v3       = naite.restore("user-42", v1, v2); // v1 내용으로 새 버전. 기대 버전 v2
int                 removed  = naite.prune("user-42", Retention.keepLast(100).andMaxAge(Duration.ofDays(90)));
```

```java
// Spring 없이
Naite naite = Naite.jdbc(dataSource).retention(policy).build();  // Clock도 여기서 준다
Naite.createSchema(dataSource);                                  // 또는 jar 안의 SQL을 Flyway에 넣기
naite.on(connection).save(...);                                  // 호출자의 트랜잭션에 참여
Naite memory = Naite.inMemory().build();
```

| 상황 | 결과 |
|---|---|
| 기대 버전이 다름 | `VersionConflictException`. 기대 버전과, 알 수 있으면 실제 버전 |
| 없는 묶음이나 버전, 정리된 버전 읽기 | `VersionNotFoundException` |
| 없는 묶음의 최신 / 목록 / 정리 | 빈 `Optional` / 빈 목록 / 0 |
| 해시 불일치, 깨진 payload, 모르는 형식 번호 | `CorruptedVersionException` |
| 그 밖의 DB 오류 | `StorageException`. 원인 `SQLException` 포함 |
| 잘못된 입력, 없는 키 제거 | `IllegalArgumentException` |

- 예외는 모두 unchecked다. 메시지에 문서 내용을 넣지 않는다.
- `Naite.jdbc(dataSource)`로 만든 객체는 연결을 얻어 스스로 커밋·롤백한다.
- `on(connection)`은 커밋·롤백·닫기를 하지 않는다. 자동 커밋 연결로 저장·정리하면 `IllegalStateException`이다. 기본 격리 수준에서는 충돌이 나도 그 트랜잭션을 계속 쓸 수 있다.
- `Naite` 객체는 여러 스레드가 함께 써도 된다. `on(connection)`이 돌려준 객체는 연결과 같은 제약을 받는다.

**입력 제한**

| 대상 | 제한 |
|---|---|
| 문서 | UTF-8 16MiB 이하 |
| 묶음의 문서 합계 | 64MiB 이하 |
| 묶음 이름, 문서 키 | 비어 있지 않은 UTF-8 1,024바이트 이하, NUL 금지 |
| 작성자 / 설명 | UTF-8 1,024바이트 / 8KiB 이하, NUL 금지. 없어도 됨 |
| 모든 문자열 | 짝이 없는 서로게이트 금지. UTF-8로 바꾸면 다른 글자가 되기 때문이다 |

payload에 적힌 크기도 이 제한으로 확인한 뒤 메모리를 잡는다. 깨진 값이 큰 할당을 일으키지 않게 한다.

## 8. 코드 구성

| 부분 | 하는 일 |
|---|---|
| `io.github.colamong.naite` | 공개 API |
| `….naite.spi` | `BundleStorage`. 저장소가 잠금·읽기·쓰기를 맡는 경계 |
| `….naite.internal` | 델타 부호화, payload 형식, 복원, 해시. 두 저장소가 함께 쓴다 |
| `….naite.memory`, `….naite.jdbc` | 저장소 구현 |
| `naite-spring-boot-starter` | 자동 설정, 표 만들기, `@Transactional` 참여 |
| `example` | 버전 목록·비교·복원 화면이 있는 작은 예제. 배포하지 않는다 |
| `bench` | 벤치마크. 배포하지 않는다 |

- 메모리용도 같은 부호화와 복원 코드를 쓴다. 저장 형식의 결함을 DB 없이 찾을 수 있다.
- `BundleStorage`는 공개하지만 1.0 전에는 바뀔 수 있다고 적는다.
- 핵심부의 실행 의존성은 `zstd-jni`와 `java-diff-utils`다. PostgreSQL 드라이버는 쓰는 쪽이 넣는다.
- 배포물은 `io.github.colamong:naite`와 `naite-spring-boot-starter`다. 빌드는 Gradle(Kotlin DSL)이다.
- 핵심부는 `createSchema`를 부를 때만 표를 만든다. starter는 표가 없으면 만든다. JaVers와 같은 기본값이고, Flyway를 쓰면 설정으로 끈다. 이미 있는 표는 고치지 않는다.
- starter는 구현 시점에 지원 중인 Spring Boot 버전들로 시험한다.
- `zstd-jni`는 1.6.0-3에서 시작한다.
- 지원 PostgreSQL은 16 이상이다. CI에서 16과 최신 안정판을 시험한다.

## 9. 시험

| 시험 | 확인하는 것 |
|---|---|
| 공용 계약 시험 | 메모리용과 JDBC용이 같은 결과를 낸다 |
| 무작위 이력 | 저장·정리·읽기를 섞고 전체 스냅숏 모델과 바이트 단위로 비교한다. 실패하면 씨앗 값을 출력한다 |
| 동시성 | 같은 묶음 동시 저장, 저장 중 읽기, 정리 중 읽기. `READ COMMITTED`와 `REPEATABLE READ` |
| 손상 | 저장 바이트를 바꾸면 잘못된 내용 대신 예외가 난다 |
| 형식 고정 | 저장해 둔 v1 payload를 이후 버전도 읽는다 |
| 경계값 | 빈 묶음, 빈 문서, 최대 크기, 1MiB를 넘는 문서의 델타 크기, 지웠다 다시 만든 키, 거꾸로 가거나 앞서간 시계, 빈 상태 저장 뒤 정리 |

JDBC 시험은 접속 주소를 환경 변수로 받는다. 컨테이너 도구에 묶이지 않는다. 주소가 없으면 건너뛰었다고 표시하고, CI에서는 실패로 처리한다.

## 10. 합격선

### 10.1 기준

| # | 항목 | 합격선 |
|---|---|---|
| 1 | 저장 크기, 40KB 이상 묶음 × 100버전 | 스냅숏의 5% 이하 (모든 묶음) |
| 2 | 저장 크기, 20KB 미만 묶음 × 50버전 이상 | 스냅숏의 20% 이하 |
| 3 | 최신 버전 읽기 p99 | 스냅숏 읽기의 1.5배 이하 |
| 4 | 임의 버전 읽기 p99, 100버전 | 스냅숏 읽기의 3배 이하 |
| 5 | 100 → 1,000버전일 때 임의 읽기 p99 | 1.5배 이하로만 증가 |
| 6 | 동시 쓰기 처리량, 다른 묶음 64개·연결 16개 | 스냅숏의 70% 이상 |
| 7 | 같은 묶음에 32개 동시 쓰기, 1만 회 | 매번 1개만 성공, 유실 0 |
| 8 | 보관 정리 1,000 → 100버전 | 남은 버전 행의 재기록 0건 (`xmin` 비교) |
| 9 | 무작위 이력 10만 버전 | 바이트 단위 일치 |
| 10 | 손상 1만 건 | 잘못된 내용을 돌려준 경우 0 |
| **11** | JaVers·Envers 대비 저장 크기 | 더 작은 쪽의 **50% 이하** (모든 이력), 중앙값 **25% 이하** |
| **12** | JaVers·Envers 대비 p99: 저장, 최신 읽기, 임의 버전 읽기, 목록, 비교 | **다섯 가지 모두 더 빠른 쪽보다 빠름** |
| **13** | 보관 정책: 1,000 → 100버전 정리 뒤 남은 버전의 읽기·비교 | 공식 API로 **모두 성공** |
| **14** | 빈 Spring Boot 프로젝트에서 저장·비교·복원까지 | 의존성 1개, 코드 **10줄 이하**, 직접 쓰는 SQL 0줄. CI가 매번 확인 |
| **15** | 처음 보는 Java 개발자 3명 | README만 보고 **10분 안에 3명 모두 성공**, 2명 이상이 "다음에 쓰겠다" |

- 1~10은 저장 구조가 맞는지, 11~15는 **사람들이 갈아탈 이유가 있는지** 본다.
- 11의 근거: 4절의 측정에서 "바뀐 문서만 압축"과 비교하면 A는 6~43%, 중앙값 21%였다. JaVers의 저장 방식을 흉내 낸 추정이고, JaVers를 직접 잰 값은 아니다.
- 12는 근거 없이 세운 목표다. 구현 초기에 먼저 재서 어려운 항목을 일찍 찾는다.
- 15는 사용자가 사람을 구해야 한다. 벤치마크로는 대신할 수 없다.

**합격선은 v0.1의 출시 조건이다.** 미달하면 구조를 고쳐 다시 잰다. 그래도 안 되면 미달한 채로 낼지 사용자가 정한다. 합격선은 낮추지 않는다. 크기와 지연이 구조를 좌우하므로 1, 4, 6, 11, 12번을 구현 초기에 먼저 잰다.

지금까지 잰 것은 4절의 CLI 크기뿐이다. 나머지는 모두 목표다.

### 10.2 시험 이력

각 저장소에서 경로를 건드린 first-parent 커밋을 최신부터 세어 고정했다. 문서는 `.md`, `.mdx`, `.adoc`만 센다. 1~8번의 크기는 버전별 평균, 9~11번은 최신 버전의 크기다. 모두 압축 전이다.

| # | 저장소와 경로 | 가장 최신 커밋 | 버전 | 크기 | 쓰는 합격선 |
|---|---|---|---|---|---|
| 1 | langchain4j `docs/docs/tutorials` | `1c8d4a550385` | 100 | 541KB | 1, 3, 4, 6 |
| 2 | spring-batch `spring-batch-docs/modules/ROOT/pages` | `0fbab24ed425` | 100 | 505KB | 1, 3, 4 |
| 3 | opentelemetry-java-instrumentation `docs` | `a8560d1d80e4` | 100 | 278KB | 1, 3, 4 |
| 4 | opentelemetry-java-instrumentation `docs/contributing` | `d5bc27516551` | 100 | 107KB | 1, 3, 4 |
| 5 | opentelemetry-java `docs` | `b7be20581d0a` | 100 | 49KB | 1, 3, 4, 6 |
| 6 | spring-batch `…/pages/step` | `ce019efc4120` | 28 | 84KB | 공개만 |
| 7 | langchain4j `docs/docs/integrations/image-models` | `fa1342c957c9` | 70 | 15KB | 2, 3 |
| 8 | langchain4j `docs/docs/integrations/web-search-engines` | `fa1342c957c9` | 52 | 6.5KB | 2, 3, 6 |
| 9 | opentelemetry-java-instrumentation `CHANGELOG.md` | `a8560d1d80e4` | 100 | 426KB | 1, 3, 4 |
| 10 | opentelemetry-java `CHANGELOG.md` | `f9a9191c3492` | 100 | 253KB | 1, 3, 4 |
| 11 | opentelemetry-java-instrumentation 전체 문서 | `df9ff47f6f67` | 1,000 | 1.6MB | 5 |

- 9번과 10번은 문서가 하나뿐인 큰 묶음이다. 버전마다 최신 행 전체가 죽은 행이 되므로 접근 A에 가장 불리하다. 일부러 넣었다.
- 항목마다 해당 이력이 **모두** 통과해야 합격이다. 이력을 바꾸거나 빼려면 이 표를 고치고 이유를 남긴다.
- 문서 전체를 매번 다시 쓰는 합성 이력은 합격선 없이 숫자만 공개한다.

### 10.3 비교 규칙

- **비교 대상:** 스냅숏 구현은 두 가지다. JSON을 `TEXT`에 넣는 방식과 JSON을 zstd로 압축해 `BYTEA`에 넣는 방식이다. 항목마다 **더 좋은 쪽과** 비교한다. 둘 다 같은 낙관적 검사를 하고, 읽기는 문서 맵을 만드는 데까지 잰다. naite 쪽에는 해시 확인 시간이 들어간다.
- **JaVers·Envers:** 문서 하나를 엔티티 하나로 두고 바뀐 문서만 저장한다. 두 도구에 가장 유리한 쓰임새다. 최신 안정판, 같은 PostgreSQL, 문서가 권하는 인덱스를 쓴다. 설정과 코드를 공개한다.
- **SaaS:** 성능은 재지 않는다. 보관 기간, 가격, 자체 설치, 비교 기능만 공식 가격표로 비교하고 확인한 날짜를 적는다.
- **재현:** 명령 하나로 모든 상대의 결과가 나와야 한다. 진 항목도 README 표에 그대로 싣는다.
- **환경:** 같은 기기에서 TCP로 접속한다. `fsync`와 `synchronous_commit`은 켠다. 데이터가 모두 메모리에 올라온 상태에서 잰다. 왕복이 긴 원격 DB는 차이를 가리므로 판정에 쓰지 않는다. 기기와 설정을 결과와 함께 공개한다.
- **크기:** `pg_total_relation_size`의 합이다. 인덱스, TOAST, 죽은 행이 들어간다. 이력마다 묶음 50개를 번갈아 저장한다.
- **정리 주기:** 짧은 시간에 몰아 넣으면 autovacuum이 돌 틈이 없다. 그래서 표마다 죽은 행이 PostgreSQL 기본 발동 조건(50 + 행 수의 20%)을 넘으면 일반 `VACUUM`을 돌린다. autovacuum이 제때 도는 상황을 흉내 낸 것이다. `VACUUM FULL`은 쓰지 않는다. 한 번도 돌리지 않은 크기도 함께 공개한다.
- **지연:** 예열 뒤 이력마다 1만 회 이상 읽는다. 묶음과 버전은 무작위로 고른다.
- **처리량:** 이력의 변경을 되풀이하며 60초씩 5회 잰 중앙값이다. 범위도 공개한다.

## 11. 알려진 약점

- **최신 문서가 깨지면** 가장 가까운 전문 행까지의 과거 버전도 읽을 수 없다. 그 문서를 바꾸거나 전문 행을 만드는 저장도 손상 예외로 실패한다. 알아챌 수는 있지만 고치지는 못한다. DB 백업이 필요하다.
- **앞서간 시계:** 시계가 1년 앞선 서버가 한 번 저장하면, 그 뒤 버전도 같은 시각으로 기록돼 최대 기간 정책이 그만큼 늦게 지운다. `keepLast`는 영향이 없으므로 둘을 함께 쓰라고 안내한다.
- **죽은 행:** autovacuum이 밀리면 크기 이득이 줄어든다. 쓰기가 몰리면 정리하지 않은 크기에 가까워지므로 그 숫자도 공개한다.
- **통째로 다시 쓰는 문서**에서는 델타 이득이 거의 없다.
- **네이티브 의존성:** `zstd-jni`가 지원하지 않는 환경에서는 쓸 수 없다.
- **삭제의 한계:** 지운 행은 PostgreSQL이 정리할 때까지 디스크와 백업에 남는다.

## 12. 다음 버전으로 미룬 것

**v0.2 후보(갈아탈 이유를 늘리는 것):** 줄마다 누가 언제 썼는지(blame), 문서 하나의 이력, JaVers에서 옮기는 도구, MySQL, rebase.

**그 밖:** 묶음 행까지 지우는 삭제, 스냅숏 가져오기 전용 기능, `SERIALIZABLE` 지원, 이름 바꾸기 감지, 태그·고정 버전, 캐시, 묶음 사이 중복 제거.

## 13. 구현자에게 맡기는 것

클래스 나누기, SQL 문장의 구체적 모양, 시험 도구, 벤치마크 코드 구조. 5.2절의 형식, 6절의 순서, 10절의 규칙은 구현 중에 임의로 바꾸지 않는다. 바꿔야 하면 이 문서를 먼저 고쳐 사용자의 승인을 받는다.

## 14. 출처

- JaVers 삭제 미지원: https://github.com/javers/javers/discussions/1357 · 압축 요청: https://github.com/javers/javers/issues/947
- Envers deprecated: https://github.com/hibernate/hibernate-orm/blob/main/documentation/src/main/asciidoc/userguide/chapters/envers/Envers.adoc
- Liveblocks: https://liveblocks.io/pricing · Tiptap: https://tiptap.dev/pricing.md
- pg-xpatch: https://github.com/ImGajeed76/pg-xpatch
