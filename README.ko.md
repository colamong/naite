# naite

**내 PostgreSQL에 붙이는 텍스트 문서 버전 기록. 의존성 하나, 서버 없음.**

[![ci](https://github.com/colamong/naite/actions/workflows/ci.yml/badge.svg)](https://github.com/colamong/naite/actions/workflows/ci.yml)
[English](README.md)

위키, 프롬프트, 정책, 설정처럼 사람이 고치는 글을 Java 애플리케이션에 저장하다 보면 언젠가 이런 질문이 옵니다. 뭐가 바뀌었나요?
예전 내용으로 되돌릴 수 있나요? naite는 문서 묶음의 버전을 저장하고, 목록을 보여 주고, 비교하고, 복원합니다. 필요 없어진 옛 버전도
지웁니다.

![버전 목록과 최신 버전의 변경 내용을 보여 주는 안내서 화면](docs/images/example.png)

이 화면은 [예제 애플리케이션](example)입니다. naite를 쓰는 컨트롤러는 90줄입니다.
`scripts/pg-start.sh && ./gradlew :example:run`으로 띄울 수 있습니다.

## 시작하기

Java 21과 PostgreSQL 16 이상이 필요합니다. Spring Boot 4.1이나 4.2에서는 이렇게 넣습니다.

```kotlin
dependencies {
    implementation("io.github.colamong:naite-spring-boot-starter:0.5.0")
    runtimeOnly("org.postgresql:postgresql")
}
```

<details>
<summary>Maven</summary>

```xml
<dependency>
  <groupId>io.github.colamong</groupId>
  <artifactId>naite-spring-boot-starter</artifactId>
  <version>0.5.0</version>
</dependency>
<dependency>
  <groupId>org.postgresql</groupId>
  <artifactId>postgresql</artifactId>
  <scope>runtime</scope>
</dependency>
```

</details>

`Naite`를 주입받아 씁니다. 표 세 개는 시작할 때 `spring.datasource`의 DB에 만들어집니다. 아래 클래스는 모두
`io.github.colamong.naite` 패키지에 있고, `bundle`은 `"handbook"`처럼 직접 정하는 이름입니다.

```java
long v1 = naite.save(bundle, 0, Map.of("guide.md", "Hello\n", "faq.md", "Q&A\n"));
long v2 = naite.save(bundle, v1, Map.of("guide.md", "Hello, world\n", "faq.md", "Q&A\n"), Commit.by("ada"));

BundleDiff diff = naite.diff(bundle, v1, v2);
System.out.println(diff.toUnifiedDiff());

long v3 = naite.restore(bundle, v1, v2); // v1 is back, as a new version
System.out.println(naite.read(bundle, v3).documents());
naite.versions(bundle).forEach(System.out::println);
```

**묶음**(bundle)은 버전 번호 하나를 함께 쓰는 문서들입니다. 저장할 때마다 어느 버전을 보고 고쳤는지 적습니다. 새 묶음을 만들
때는 `0`을 적습니다. 그사이 다른 사람이 저장했다면 `VersionConflictException`이 나고 아무것도 쓰지 않습니다.

**`Map`은 묶음의 전체 내용입니다. `Map`에 없는 문서는 지워집니다.** 바뀐 문서만 보내려면 `Changes`를 씁니다.

```java
Snapshot latest = naite.latest(bundle).orElseThrow();
try {
    naite.save(bundle, latest.version(), Changes.builder().put("guide.md", "Hi\n").remove("faq.md").build());
} catch (VersionConflictException e) {
    // 최신 버전을 다시 읽어 변경을 다시 적용하거나, 고친 사람에게 물어봅니다.
}
```

저장하기 전에 무엇이 바뀌는지 보여 주려면 문서끼리 바로 비교합니다.

```java
Snapshot latest = naite.latest(bundle).orElseThrow();
BundleDiff diff = naite.diff(latest.documents(), draft); // 읽거나 저장하지 않습니다

// 승인한 뒤에 저장합니다. 그사이 다른 사람이 저장했다면 VersionConflictException이 납니다.
naite.save(bundle, latest.version(), draft);
```

이 `diff`는 어떤 `Map` 두 개든 비교합니다. 옛 버전과 초안, 초안 두 개를 비교할 수 있고, 첫 버전은 `Map.of()`와 비교하면 됩니다.
너무 긴 문서처럼 `save`가 거부할 초안은 `diff`도 거부합니다([설정](#설정)).

어떤 문서가 바뀌었는지만 찾습니다. 줄 단위 비교는 `lines()`나 `toUnifiedDiff()`를 부를 때 하고, 문서가 길수록 오래 걸립니다.

문서 하나의 이력도 볼 수 있습니다. 그 문서를 바꾼 버전만 모으거나, 줄마다 어느 버전에서 쓴 것인지 찾습니다.

```java
naite.versions(bundle, "faq.md").forEach(System.out::println);

for (BlamedLine line : naite.blame(bundle, "faq.md", 12)) { // 12번 버전의 내용을 기준으로 봅니다
    String who = line.changedIn().flatMap(VersionInfo::author).orElse("?");
    System.out.print(who + "  " + line.text());
}
```

옛 버전을 지웠다면, 남은 가장 오래된 버전에 이미 있던 줄은 누가 썼는지 알 수 없습니다. 그런 줄의 `changedIn()`은 비어 있습니다.
`restore`로 돌아온 줄은 복원한 버전이 쓴 것으로 나옵니다. 문서 이름을 바꾸면 이어서 보지 않습니다. naite는 이름 바꾸기를
삭제와 추가로 저장하기 때문입니다. 둘 다 이력을 거슬러 올라가며 찾으므로, 멀리 갈수록 [오래 걸립니다](#문서-하나의-이력).

알아 두면 좋은 점입니다.

- `versions`는 최신 버전부터 보여 줍니다. 버전마다 `version()`, `createdAt()`, `author()`, `message()`가 있습니다. 나눠 읽을
  때는 `versions(bundle, from, limit)`을 씁니다.
- 지워졌거나 없는 버전을 읽으면 `VersionNotFoundException`이 납니다. 묶음이 없을 때 `latest`는 빈 `Optional`을 돌려줍니다.
  그 버전에 없는 문서를 `blame`으로 찾으면 `DocumentNotFoundException`이 납니다.
- 내용이 같아도 저장하면 새 버전이 생기고, `max-versions`와 `min-versions` 개수에도 들어갑니다.
- 자세한 설명은 Javadoc에 있습니다. [Naite.java](naite/src/main/java/io/github/colamong/naite/Naite.java)부터 보세요.

### 설정

| 이름 | 기본값 | |
|---|---|---|
| `naite.schema.create` | `true` | 시작할 때 없는 표를 만듭니다. Flyway나 Liquibase로 [schema.sql](naite/src/main/resources/io/github/colamong/naite/postgresql/schema.sql)을 실행한다면 끄세요 |
| `naite.retention.max-versions` | 없음 | 묶음의 버전이 이 개수를 넘으면 오래된 것부터 지웁니다 |
| `naite.retention.max-age` | 없음 | 새 버전으로 바뀐 지 이보다 오래된 버전을 지웁니다. 예: `90d`. 단위가 없으면 일로 셉니다 |
| `naite.retention.min-versions` | 없음 | `max-age`가 지났어도 최근 버전을 이만큼 남깁니다 |
| `naite.limits.document-size` | `16MB` | 새로 넣거나 고친 문서가 이보다 길면 저장과 비교를 거부합니다. 낮출 수만 있습니다 |
| `naite.limits.bundle-size` | `64MB` | 묶음의 문서를 모두 합친 크기에 같은 제한을 겁니다. 낮출 수만 있습니다 |
| `naite.head-cache` | `16MB` | 최신 버전을 기억하는 데 쓸 메모리입니다. 같은 내용을 다시 받아 압축을 풀지 않아도 됩니다. `0`이면 끕니다 |

**모르는 사람이 올린 문서를 받는다면 제한을 낮추세요.** 예를 들어 `1MB`와 `10MB`로 정합니다. 비교에 걸리는 시간도 함께 줄어듭니다.
일부러 느리게 만든 문서(한 글자 줄로만 채움)를 M 시리즈 Mac에서 재면 10MB 묶음에 `toUnifiedDiff()`는 약 3초, 문서마다 `lines()`를
부르면 약 13초 걸립니다. 보통 문서는 밀리초 안에 끝납니다. 제한은 `after`에서 바뀐 내용에 적용합니다. `before`도 밖에서 받은
것이면 `naite.diff(Map.of(), before)`로 먼저 확인하세요.
이미 저장한 문서는 그대로 읽고 복원할 수 있습니다. Spring 없이 쓸 때는 빌더의 `maxDocumentBytes`와 `maxBundleBytes`를 부릅니다.
한 사람이 요청을 너무 자주 보내는 것은 naite가 막지 않습니다.
`blame`은 문서가 바뀐 버전마다 비교를 다시 하므로, 이런 문서에서는 위 시간이 여러 번 걸릴 수 있습니다. `blame`과 `lines()`는 줄 수만큼
메모리도 씁니다. 줄바꿈만으로 채운 16MB 문서에는 힙 1GB가 모자랐고 2GB면 충분했습니다.

**서버는 몇 대든 함께 쓸 수 있습니다.** 서버가 기억하는 최신 버전은 틀릴 수 있다고 보고, 읽거나 저장하는 바로 그 문장에서 DB가
맞는지 확인합니다. 그래서 다른 서버가 저장한 버전을 놓치거나 덮어쓰지 않습니다. 호출하는 쪽의 트랜잭션 안에서는 최신
버전의 압축을 푸는 일만 줄고, 저장할 때는 DB를 한 번이 아니라 두 번 왕복합니다. 절반은 읽기에 쓰고 글을 그대로 담습니다. ASCII만
있는 문서는 글자마다 1바이트, 그 밖의 문서는 2바이트쯤입니다. Spring 없이 쓸 때는 빌더의 `headCacheBytes`로 정합니다.

#### 옛 버전을 언제 지울까요?

| 원하는 것 | 설정 |
|---|---|
| 모두 남기기 | 아무것도 쓰지 않음 |
| 최근 100개만 남기기 | `max-versions: 100` |
| 90일이 지나면 지우기 | `max-age: 90d` |
| 90일이 지나면 지우되, 되돌릴 수 있게 10개는 남기기 | `max-age: 90d`와 `min-versions: 10` |

`max`가 붙은 둘은 지우는 기준입니다. `min-versions`는 `max-age`가 지울 버전을 남기는 기준이라 혼자 쓰면 아무 일도 하지
않습니다. 최신 버전은 항상 남고, 개수에도 들어갑니다.

예를 들어 1년 전에 만든 버전 12개가 있는 문서를 오늘 고쳤다고 합시다. `max-age: 90d`만 쓰면 12와 13이 남습니다. 12의 90일은
13으로 바뀐 오늘부터 세기 때문입니다. `min-versions: 10`을 더하면 4부터 13까지 남습니다.

Java에서는 `Retention.maxAge(Duration.ofDays(90)).andMinVersions(10)`으로 씁니다. 옛 버전은 저장할 때마다 같은 트랜잭션에서
지웁니다. 더는 저장하지 않는 묶음은 저절로 정리되지 않습니다. 가끔 직접 정리하세요.
`naite.bundles().forEach(name -> naite.prune(name, retention))`

**개인정보처럼 기한 안에 꼭 지워야 하는 데이터라면 `min-versions`를 쓰지 말고** 위의 정리를 매일 실행하세요. 그래도 최신
버전은 남으므로, 먼저 그 데이터를 뺀 내용을 저장해야 합니다.

`@Transactional` 안에서는 그 트랜잭션에 참여합니다. 애플리케이션의 표와 새 버전이 함께 저장되거나 함께 취소됩니다.

### Spring 없이

```java
Naite naite = Naite.jdbc(dataSource).retention(Retention.maxVersions(100)).build(); // io.github.colamong:naite:0.5.0
Naite.createSchema(dataSource);
naite.on(connection).save(bundle, v1, changes); // 호출한 쪽의 트랜잭션에 참여
Naite fake = Naite.inMemory().build();          // 시험용
```

`on(connection)`은 커밋, 롤백, 연결 닫기를 하지 않습니다. 모두 호출한 쪽의 몫입니다. 저장하려면 auto-commit을 꺼야 합니다.
메모리 방식은 연결을 쓰지 않으므로 null을 넘겨도 됩니다. 대신 저장이 바로 반영되고 롤백해도 취소되지 않습니다. 롤백이
중요한 동작은 PostgreSQL로 시험하세요.

### LangChain4j 에이전트의 스킬

[스킬](https://agentskills.io) 하나는 `SKILL.md`와 그 옆의 파일들이므로, 스킬 하나를 묶음 하나로 저장할 수 있습니다.
[이 예제](example-langchain4j)에서는 에이전트가 스킬 두 개를 쓰는 동안 둘 다 고친 뒤 하나만 되돌립니다. 에이전트는 다음 메시지부터
최신 버전을 씁니다. 언어 모델 자리에는 스킬 내용을 그대로 답하는 가짜 모델을 넣었습니다.

```bash
scripts/pg-start.sh && ./gradlew :example-langchain4j:run
```

[StoredSkills.java](example-langchain4j/src/main/java/io/github/colamong/naite/example/langchain4j/StoredSkills.java)가
저장된 버전을 LangChain4j 1.26의 `Skill`로 바꿉니다. 18줄이고, 그중 절반 가까이는 `SKILL.md`의 머리말(front matter)을 읽는 코드입니다.
LangChain4j는 디렉터리나 클래스패스에 있는 파일의 머리말만 읽어 주기 때문입니다. 스킬에 딸린 이미지 같은 바이너리 파일은
naite에 저장할 수 없습니다. 되돌려도 채팅 메모리에 이미 들어간 옛 내용은 그대로 남습니다.

## 지금 쓰는 방법과 비교

2026-12-26에 확인했습니다.

| | naite | 표에 JSON 복사본 저장 | JaVers 7.14 | Hibernate Envers 7.4 |
|---|---|---|---|---|
| 용도 | 텍스트 문서 | 무엇이든 | 객체 그래프 | JPA 엔티티 |
| 버전마다 저장하는 것 | 차이 | 전부 | 바뀐 객체 전체 | 바뀐 행 전체 |
| 줄 단위 비교 | 있음 | 직접 구현 | 내장 기능 없음 | 없음 |
| 옛 버전 정리 | 개수, 기간, 둘 다 | 직접 구현 | [지원하지 않음](https://github.com/javers/javers/discussions/1357) | 공개 API 없음 |
| 깨진 행 감지 | 읽을 때마다 | 없음 | 없음 | 없음 |
| DB | PostgreSQL | 무엇이든 | [여러 가지](https://javers.org/documentation/repository-configuration/) | 여러 가지 |
| 상태 | 새 프로젝트, 0.x | | 성숙함 | [ORM 8.0부터 deprecated](https://github.com/hibernate/hibernate-orm/blob/main/documentation/src/main/asciidoc/userguide/chapters/envers/Envers.adoc). 핵심 모듈의 `@Audited`를 권함 |

Liveblocks나 Tiptap 같은 호스팅 편집기도 버전을 보관하고 실시간 편집까지 해 줍니다. 보관 기간은 요금제마다 다르고 데이터는 그쪽에
있습니다.

### 이럴 때는 쓰지 마세요

- 여러 명이 한 문서를 동시에 입력합니다. Liveblocks, Tiptap, Yjs가 맞습니다.
- 객체를 감사하고 어느 필드가 바뀌었는지 조회합니다. JaVers가 맞습니다.
- 이미지 같은 이진 파일이나 16MiB가 넘는 문서를 저장합니다.
- DB가 PostgreSQL이 아닙니다.
- 문서를 매번 통째로 새로 씁니다. 저장할 차이가 남지 않습니다.

## 측정값

오픈소스 프로젝트의 실제 문서 이력을 한 컴퓨터와 같은 PostgreSQL에서 2026-12-28에 0.4.0의 코드로 쟀습니다([마지막 표](#문서-하나의-이력)만 다릅니다). JaVers와 Envers에는
유리한 방식을 썼습니다. 문서 하나를 엔티티 하나로 두고 바뀐 문서만 저장했습니다. [결과 원본](bench/results),
[조건](docs/design.md), 코드가 모두 저장소에 있습니다. `./gradlew :bench:run --args="versus"`로 다시 잴 수 있습니다.

**크기**는 묶음 하나와 그 이력 전체이고, 묶음 50개의 평균입니다. 색인과 죽은 행을 포함합니다. autovacuum이 돌 시점마다
vacuum했습니다. [한 번도 하지 않으면](#한계) naite는 이력에 따라 1.7~22배를 차지했습니다.

| 이력 | 묶음 | 버전 | naite | 압축한 JSON 복사본 | JaVers | Envers |
|---|---|---|---|---|---|---|
| langchain4j tutorials | 541 KB | 100 | **527 KB** | 13.7 MB | 5.7 MB | 5.5 MB |
| Spring Batch reference | 505 KB | 100 | **392 KB** | 13.8 MB | 1.6 MB | 1.5 MB |
| OpenTelemetry instrumentation, all docs | 278 KB | 100 | **209 KB** | 5.8 MB | 439 KB | 422 KB |
| OpenTelemetry instrumentation, contributing guide | 107 KB | 100 | **110 KB** | 3.4 MB | 900 KB | 858 KB |
| Spring Batch, step chapter | 84 KB | 28 | **82 KB** | 683 KB | 268 KB | 243 KB |
| OpenTelemetry Java docs | 49 KB | 100 | **71 KB** | 1.7 MB | 171 KB | 162 KB |
| langchain4j image models | 15 KB | 70 | **49 KB** | 353 KB | 500 KB | 438 KB |
| langchain4j search engines | 6.5 KB | 52 | **28 KB** | 150 KB | 295 KB | 239 KB |
| OpenTelemetry instrumentation changelog | 426 KB | 100 | **346 KB** | 7.2 MB | 10.9 MB | 10.8 MB |
| OpenTelemetry Java changelog | 253 KB | 100 | **264 KB** | 5.2 MB | 7.8 MB | 7.6 MB |

JaVers와 Envers 중 작은 쪽의 3%~50%이고 중앙값은 12%입니다.

**속도**는 99번째 백분위수(마이크로초)이고 `naite / JaVers와 Envers 중 빠른 쪽`으로 적었습니다. 작을수록 좋습니다. naite가 이긴
칸은 굵게 표시했습니다. 괄호 안은 `naite.head-cache`를 끈 값이고, 캐시를 쓰는 저장과 최신 읽기에만 적었습니다. 같은 컴퓨터의
DB에 연결 하나로, 예열한 뒤에 쟀습니다. 비교는 바뀐 문서를 찾아 본문을 읽는 데까지이고, 바뀐 줄을 계산하는 시간은 넣지 않았습니다. 값마다 최대
10,000번 호출했습니다. 느린 쪽은 더 적게 호출했지만 적어도 1,000번입니다. 정확한 횟수는 결과 원본에 있습니다.

| 이력 | 저장 | 최신 읽기 | 아무 버전 읽기 | 목록 | 비교 |
|---|---|---|---|---|---|
| langchain4j tutorials, 541 KB | **2,441** (2,724) / 2,595 | **908** (1,319) / 1,081 | 1,543 / 1,231 | 81 / 80 | 2,554 / 1,872 |
| OpenTelemetry Java docs, 49 KB | **2,157** (3,033) / 2,769 | **68** (222) / 185 | 474 / 431 | 78 / 76 | **351** / 498 |
| langchain4j search engines, 6.5 KB | **685** (921) / 1,182 | 964 (1,211) / 749 | **983** / 1,062 | 67 / 64 | **263** / 471 |
| OpenTelemetry instrumentation changelog, 426 KB | **15,753** (16,703) / 18,317 | **572** (832) / 791 | 1,658 / 801 | 78 / 74 | 2,707 / 1,969 |

**20개 중 10개를 이겼습니다.** 캐시를 끄면 4개를 이기고 1개는 비깁니다. 바뀐 칸 중 둘은 캐시를 쓰지 않는 읽기라 측정 오차입니다.
비긴 49KB의 목록과, 이번에 1,094가 나와 진 6.5KB의 아무 버전 읽기입니다. 원래 목표는 20개를 모두 이기는 것이었습니다.
큰 문서 하나뿐인 묶음의 옛 버전이 가장 느립니다. 작은 차이를 여러 번 차례로 적용해야 합니다. 목록의 차이는 1~5마이크로초입니다.

캐시가 도움이 된 것은 같은 묶음 10개를 되풀이해 읽는 측정이기 때문입니다. 괄호 안은 같은 측정을 캐시 없이 한 값입니다.
어쩌다 한 번 읽는 묶음은 재지 않았습니다.
541KB와 426KB에서는 묶음 10개의 글이 naite의 어림으로 약 10.6MB와 8.1MB라서, 읽기에 쓰는 8MB(기본값의 절반)를 넘습니다.
기억에서 찾은 횟수를 세지는 않았습니다. 다만 이 두 줄의 99번째 백분위수는 글의 압축을 다시 푼 읽기이고, 중앙값은 풀지 않은 읽기일
가능성이 큽니다.

| 최신 읽기의 중앙값 | 541 KB | 49 KB | 6.5 KB | 426 KB |
|---|---|---|---|---|
| naite | 81 | 35 | 116 | 75 |
| naite, 캐시 끔 | 959 | 170 | 196 | 521 |
| JaVers와 Envers 중 빠른 쪽 | 843 | 150 | 122 | 588 |

측정하는 동안 같은 컴퓨터에서 다른 프로그램도 돌았고, 누구에게 얼마나 영향을 줬는지는 재지 않았습니다. 모두 짧게 번갈아 쟀습니다.
같은 측정을 두 번 했고, 미리 정한 대로 첫 번째 값을 실었습니다. 몇몇 값은 양쪽 모두 두 번 사이에 크게 달랐습니다. 두 번째에는
426KB의 저장이 3,140 / 3,813, 6.5KB의 최신 읽기가 90 / 79였습니다. 그때는 11개를 이겼고 캐시를
끄면 8개였습니다. 승패가 바뀐 것은 캐시를 켰을 때 20개 중 49KB의 목록 하나이고, 껐을 때는 4개입니다.
캐시를 끈 값도 크게 달라, 541KB의 최신 읽기는 1,319에서 2,879로, 49KB의 저장은 3,033에서 520으로 바뀌었습니다.

**동시 저장**은 연결 16개와 묶음 64개로 압축한 JSON 복사본과 비교했습니다. 초당 저장 횟수가 541KB 묶음에서 1.81배,
49KB 묶음에서 2.21배이고, 6.5KB 묶음에서는 0.73배로 느립니다. 캐시를 끄면 DB를 한 번 더 왕복해서 1.69배, 1.37배, 0.49배입니다.

### 문서 하나의 이력

가장 자주 바뀐 문서로 잰 시간입니다. 99번째 백분위수(밀리초)이고, 0.5.0의 코드로 2026-12-31에 쟀습니다. `versions`는 이력을
끝까지 훑고, `blame`은 모든 줄의 출처를 찾으면 멈춥니다. 오른쪽
숫자는 같은 답에 필요한 버전을 하나씩 읽기만 한 시간입니다. 읽은 내용을 견주는 시간은 넣지 않았습니다.

| 이력 | 바뀐 버전 | `versions(bundle, key)` / 읽기만 | `blame` / 읽기만 |
|---|---|---|---|
| langchain4j tutorials, 541 KB | 100개 중 45개 | **7.1** / 119 | **12.3** / 114 |
| OpenTelemetry Java docs, 49 KB | 100개 중 6개 | **0.5** / 20.7 | **0.5** / 9.9 |
| langchain4j search engines, 6.5 KB | 52개 중 51개 | **0.4** / 5.6 | **0.5** / 5.6 |
| OpenTelemetry instrumentation changelog, 426 KB | 100개 중 100개 | **16.5** / 105 | **25.0** / 106 |

시작한 버전에서 답이 있는 버전까지 멀수록 오래 걸립니다. 다른 문서는 계속 바뀌는데 찾는 문서만 거의 바뀌지 않으면
멀리까지 가야 합니다. 한 줄씩 고친 버전 1만 개를 저장하고, 찾는 문서는 그중 한 번만 고쳤습니다. `versions`와 `blame`은 문서 9개
묶음에서 0.06초와 0.05초, 27개에서 0.17초와 0.19초, 227개에서 0.46초와 0.44초가 걸렸습니다. `./gradlew :bench:run --args="document"`로 다시 잴 수 있습니다.

시험에서는 무작위 버전 10만 개를 바이트 단위로 비교하고, 저장된 행을 1만 번 무작위로 망가뜨려 틀린 내용이 한 번도 나오지 않는지
확인하고, 한 묶음에 32개가 동시에 저장하는 경쟁을 1만 번 되풀이합니다. 문서 하나의 이력과 `blame`은 무작위 이력 1만 개에서 훨씬 단순한
구현과 결과를 견줍니다.

**아직 확인하지 못한 것.** naite를 처음 보는 개발자 세 명이 이 문서만 보고 따라 하는 과정을 지켜보려 했지만 하지 못했습니다. 대신
naite를 처음 보는 AI 에이전트 셋에게 이 문서를 주고 작은 애플리케이션을 만들게 했습니다. 셋 다 성공했지만, 몇 가지는 추측하거나
jar에서 찾아야 했습니다. 그 내용은 위에 설명을 넣었습니다.
naite를 쓰겠느냐는 물음에는 하나가 쓰겠다고, 둘이 아직은 아니라고 답했습니다. 0.x이고 그때는 Maven Central에 없다는 점이 주된
이유였습니다. 이 결과로 사람도 그럴 것이라고 말할 수는 없습니다. 막히는 곳이 있으면
[이슈](https://github.com/colamong/naite/issues)로 알려 주세요.

## 한계

- **0.x입니다.** 마이너 버전에서 API가 바뀔 수 있습니다. 0.1.0이 저장한 내용은 이후 버전도 읽습니다.
- **손상은 찾기만 하고 고치지 못합니다.** 최신 버전의 문서가 깨지면 가장 가까운 전체 복사본까지의 옛 버전도 읽지 못할 수 있습니다. 그 문서를
  읽어야 하는 `save`도 `CorruptedVersionException`으로 실패합니다. 이때 `naite.repair(bundle, version, documents, commit)`을
  부르면 넘겨준 내용이 새 버전으로 저장됩니다. 깨진 버전은 다른 버전처럼 이력으로 옮겨지고 보관 설정도 적용됩니다.
  깨진 내용을 되살리지는 못합니다. 어느 묶음이 깨졌는지는 예외의 `bundle()`이 알려 줍니다. `NewerFormatException`은
  대개 손상이 아닙니다. 더 새 naite가 저장한 버전이라는 뜻이므로, 고치지 말고 naite를 올리세요.
- **SQL로 내용을 볼 수 없습니다.** 문서를 압축해 저장하므로 `psql`에는 바이트만 보입니다. naite로 읽어야 합니다.
- **vacuum이 중요합니다.** 저장하면 최신 문서 행이 바뀌고 옛 행은 PostgreSQL이 나중에 정리합니다. autovacuum보다 훨씬 빠르게
  저장하면 공간을 더 씁니다. 한 번도 정리하지 않으면 저희 이력에서 1.7~22배였고, 그 크기도 결과 원본에 있습니다.
- **시계.** 시계가 크게 앞선 서버가 한 번 저장하면 `max-age`가 그 뒤 버전을 늦게 지웁니다. `max-versions`를 함께 쓰세요.
- **네이티브 코드.** 압축에 [zstd-jni](https://github.com/luben/zstd-jni)를 쓰므로 이 라이브러리가 지원하는 환경이어야 합니다.
- **이름은 남습니다.** 빈 묶음을 저장하고 버전 하나만 남기면 내용은 모두 지워지지만 묶음 이름은 남습니다. 묶음 이름에 개인정보를
  넣지 마세요.
- 문서는 16MiB, 묶음은 64MiB까지입니다. 더 낮출 수는 있지만 높일 수는 없습니다. `SERIALIZABLE`에서는 저장과 정리를 할 수 없습니다.

## 동작 방식

최신 버전은 압축만 해서 그대로 둡니다. 저장하면 직전 버전은 새 버전에서 되돌아가는 방법을 적은 행 하나가 됩니다. 새 글을 사전으로 쓰는
zstd 압축입니다. 그래서 최신 버전을 읽을 때는 차이를 적용하지 않고, 옛 버전을 지울 때는 다른 행을 다시 쓰지 않습니다. 가끔 전체
복사본을 두어 읽을 때 거슬러 가는 거리를 제한합니다. 나이테도 가장 바깥이 최신이고 안쪽에 과거가 남습니다.

## 기여

[CONTRIBUTING.md](CONTRIBUTING.md)를 봐 주세요. 취약점은 [SECURITY.md](SECURITY.md)를 따라 주세요. 라이선스는
[Apache-2.0](LICENSE)입니다.
