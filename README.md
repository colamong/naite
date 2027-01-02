# naite

**Version history for text documents, in your own PostgreSQL. One dependency, no server.**

[![ci](https://github.com/colamong/naite/actions/workflows/ci.yml/badge.svg)](https://github.com/colamong/naite/actions/workflows/ci.yml)
[한국어](README.ko.md)

Wikis, prompts, policies, configuration: when your Java application stores text that people edit, sooner or later someone
asks what changed, who wrote a line, and how to get the old version back. naite saves, lists, compares and restores versions
of a set of documents, and removes old ones when you no longer want them.

![A handbook with a list of versions and the changes of the latest one](docs/images/example.png)

The screen is the [example application](example), a 90-line controller on top of naite.
Run it with `scripts/pg-start.sh && ./gradlew :example:run`.

## Start

naite needs Java 21 and PostgreSQL 16 or later. With Spring Boot 4.1 or 4.2:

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

Inject `Naite`. The three tables are created at startup in the database of `spring.datasource`. All classes below are in the
package `io.github.colamong.naite`, and `bundle` is a name you choose, such as `"handbook"`.

```java
long v1 = naite.save(bundle, 0, Map.of("guide.md", "Hello\n", "faq.md", "Q&A\n"));
long v2 = naite.save(bundle, v1, Map.of("guide.md", "Hello, world\n", "faq.md", "Q&A\n"), Commit.by("ada"));

BundleDiff diff = naite.diff(bundle, v1, v2);
System.out.println(diff.toUnifiedDiff());

long v3 = naite.restore(bundle, v1, v2); // v1 is back, as a new version
System.out.println(naite.read(bundle, v3).documents());
naite.versions(bundle).forEach(System.out::println);
```

A **bundle** is a named set of documents that share one version number. Every save names the version it is based on, and `0`
creates the bundle. If someone else saved in the meantime, you get a `VersionConflictException` and nothing is written.

**A `Map` is the whole content of the bundle: documents it does not name are removed.** To send only what changed, use
`Changes`:

```java
Snapshot latest = naite.latest(bundle).orElseThrow();
try {
    naite.save(bundle, latest.version(), Changes.builder().put("guide.md", "Hi\n").remove("faq.md").build());
} catch (VersionConflictException e) {
    // Read the latest version again, then apply the change to it or ask the person who made it.
}
```

To show what would change before you save it, compare the documents themselves:

```java
Snapshot latest = naite.latest(bundle).orElseThrow();
BundleDiff diff = naite.diff(latest.documents(), draft); // reads and saves nothing

// Once it is approved. If someone saved in the meantime, this throws a VersionConflictException.
naite.save(bundle, latest.version(), draft);
```

This `diff` compares any two maps: a draft with an old version, two drafts, or `Map.of()` with the first version. It refuses
a draft that `save` would refuse, for example because it is [too long](#settings).

It only finds out which documents changed. The comparison line by line runs when you call `lines()` or `toUnifiedDiff()`,
and its time grows with the length of the documents.

To follow one document, ask which versions changed it, and which version wrote each of its lines:

```java
naite.versions(bundle, "faq.md").forEach(System.out::println);

for (BlamedLine line : naite.blame(bundle, "faq.md", 12)) { // as it was in version 12
    String who = line.changedIn().flatMap(VersionInfo::author).orElse("?");
    System.out.print(who + "  " + line.text());
}
```

Where retention has removed the older versions, nobody knows any more who wrote what was already there, so `changedIn()` is
empty. A line that `restore` brings back counts as written by the restore. Renames are not followed: to naite, a renamed document
is one that was removed and one that was added. Both calls go through the history, so they take [longer](#one-document) the
further back they have to look.

Good to know:

- `versions` lists the newest first, with `version()`, `createdAt()`, `author()` and `message()`.
  `versions(bundle, from, limit)` reads one page.
- Reading a version that was removed or never existed throws `VersionNotFoundException`. `latest` returns an empty `Optional`
  if there is no such bundle. `blame` throws `DocumentNotFoundException` if the version has no such document.
- A save with the same content still makes a new version, which counts for `max-versions` and `min-versions`.
- The Javadoc has the details; start with [Naite.java](naite/src/main/java/io/github/colamong/naite/Naite.java).

### Settings

| Property | Default | |
|---|---|---|
| `naite.schema.create` | `true` | Creates missing tables at startup. Turn it off if Flyway or Liquibase runs [schema.sql](naite/src/main/resources/io/github/colamong/naite/postgresql/schema.sql) |
| `naite.retention.max-versions` | none | Removes versions of a bundle beyond this many |
| `naite.retention.max-age` | none | Removes versions that were replaced longer ago than this, for example `90d`. A number without a unit counts days |
| `naite.retention.min-versions` | none | Keeps this many of the newest versions even if `max-age` has passed |
| `naite.limits.document-size` | `16MB` | Refuses to save or compare a new or changed document that is longer. Can only be lowered |
| `naite.limits.bundle-size` | `64MB` | The same for all documents of a bundle together. Can only be lowered |
| `naite.head-cache` | `16MB` | How much memory remembers latest versions, so that they need not be sent and decompressed again. `0` turns it off |

**If people you do not trust send you documents, lower the limits**, for example to `1MB` and `10MB`. They also bound how
long a comparison takes: documents made to be slow, with one letter per line, took about 3 seconds for a 10 MB bundle with
`toUnifiedDiff()` and 13 seconds with `lines()` for each document on an M-series Mac. Usual documents take milliseconds.
The limits apply to what `after` changes. If `before` comes from outside too, check it with `naite.diff(Map.of(), before)`.
What you have saved already stays readable and can be restored. Without Spring, call `maxDocumentBytes` and `maxBundleBytes`
on the builder. naite does not limit how often someone may call you.
`blame` compares the document again for every version that changed it, so it can take that long many times over. It and `lines()`
also need memory for every line: for a 16 MB document of nothing but line breaks, 1 GB of heap was too little and 2 GB were enough.

**You can run as many servers as you like.** What a server remembers is only a guess: the database checks it in the same
statement that reads or saves, so another server's version is never missed or overwritten. Inside a transaction of yours the
cache only spares decompressing the latest version, and a save takes two round trips to the database instead of one. Half of the
memory is for reading and holds plain text: a byte per character in a document that is all ASCII, two in any other. Without
Spring, call `headCacheBytes`.

#### When should old versions go?

| You want to | Set |
|---|---|
| Keep everything | nothing |
| Keep the newest 100 versions | `max-versions: 100` |
| Remove versions after 90 days | `max-age: 90d` |
| Remove versions after 90 days, but always have 10 to go back to | `max-age: 90d` and `min-versions: 10` |

The two `max` settings remove versions. `min-versions` protects them from `max-age`, and does nothing on its own. The latest
version always stays and counts as one of them.

An example: a document has 12 versions, all a year old, and you change it today. With `max-age: 90d`, versions 12 and 13
stay. Version 12 stays because its 90 days start today, when version 13 replaced it. With `min-versions: 10` as well, versions
4 to 13 stay.

In Java, that is `Retention.maxAge(Duration.ofDays(90)).andMinVersions(10)`. Old versions are removed after each save, in the
same transaction. Bundles that nobody saves any more are not cleaned up by themselves. Do that from time to time:
`naite.bundles().forEach(name -> naite.prune(name, retention))`.

**If data has to be gone by a deadline, such as personal data, do not set `min-versions`,** and run that line every day. The
latest version stays even then: save the bundle without the data first.

Inside `@Transactional`, naite takes part in your transaction, so your own tables and the new version are saved together or
not at all.

### Without Spring

```java
Naite naite = Naite.jdbc(dataSource).retention(Retention.maxVersions(100)).build(); // io.github.colamong:naite:0.5.0
Naite.createSchema(dataSource);
naite.on(connection).save(bundle, v1, changes); // takes part in your transaction
Naite fake = Naite.inMemory().build();          // for tests
```

`on(connection)` never commits, rolls back or closes; that stays with you. Saving through it needs auto-commit off. The
in-memory variant ignores the connection, which may be null: a save takes effect at once, and a rollback does not undo it.
Test what has to be rolled back against PostgreSQL.

### Skills of a LangChain4j agent

A [skill](https://agentskills.io) is a `SKILL.md` and the files next to it, so each skill can be a bundle. In
[this example](example-langchain4j) an agent uses two skills, and both are changed while it runs. Then one of them is restored.
The agent uses the latest versions from the next message on. A mock that repeats the skill takes the place of the language model:

```bash
scripts/pg-start.sh && ./gradlew :example-langchain4j:run
```

[StoredSkills.java](example-langchain4j/src/main/java/io/github/colamong/naite/example/langchain4j/StoredSkills.java)
turns a version into a `Skill` of LangChain4j 1.26 in about 15 lines. About half of them read the front matter of `SKILL.md`,
because LangChain4j does that only for files in a directory or on the classpath. Images and other binary files of a skill do not
fit in naite. What a chat memory holds from an older version stays there after a restore.

## Compared with what you might use today

Checked on 2026-12-26.

| | naite | JSON copies in a table | JaVers 7.14 | Hibernate Envers 7.4 |
|---|---|---|---|---|
| Made for | text documents | anything | object graphs | JPA entities |
| Stores for each version | the difference | everything | each changed object, whole | each changed row, whole |
| Line-by-line comparison | yes | write it yourself | not built in | no |
| Removing old versions | count, age or both | write it yourself | [not supported](https://github.com/javers/javers/discussions/1357) | no public API |
| Detects damaged rows | yes, whenever it loads them | no | no | no |
| Databases | PostgreSQL | any | [many](https://javers.org/documentation/repository-configuration/) | many |
| Status | new, 0.x | | mature | [deprecated since ORM 8.0](https://github.com/hibernate/hibernate-orm/blob/main/documentation/src/main/asciidoc/userguide/chapters/envers/Envers.adoc) in favour of `@Audited` in the core |

Hosted editors such as Liveblocks and Tiptap keep versions too, along with real-time editing. How long they keep them
depends on the plan, and the data lives on their side.

### Do not use naite when

- several people type in the same document at the same time. Use Liveblocks, Tiptap or Yjs.
- you audit objects and want to ask which field changed. Use JaVers.
- you store images or other binary files, or documents over 16 MiB.
- your database is not PostgreSQL.
- your documents are rewritten completely each time. There is no difference left to store.

## Numbers

Measured with the code of 0.4.0 on 2026-12-28, except for the [last table](#one-document): histories of real documentation from open source projects, on one machine, with
the same PostgreSQL for everyone. JaVers and Envers got the setup that favours them: one entity for each document, and only changed
documents saved. The [raw results](bench/results), the [setup](docs/design.md) (Korean) and all code are here;
`./gradlew :bench:run --args="versus"` runs it again.

**Size** of one bundle with its whole history, indexes and dead rows included, on average over 50 bundles. The tables are vacuumed
whenever autovacuum would be due; [without any vacuum](#limits) naite took 1.7 to 22 times as much, depending on the history:

| History | Bundle | Versions | naite | JSON copies, compressed | JaVers | Envers |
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

naite takes 3% to 50% of the smaller of JaVers and Envers, 12% in the median.

**Speed**, 99th percentile in microseconds, as `naite / faster of JaVers and Envers`. Lower is better, bold is a win for naite.
In parentheses is naite with `naite.head-cache` turned off, for the two calls that use it. One connection to a database on the same
machine, after warming up.
Comparing means finding the changed documents and loading their text, not computing the changed lines. Each number comes from up
to 10,000 calls, and from at least 1,000 for slower contenders; the raw results list the counts.

| History | Save | Read latest | Read any | List | Compare |
|---|---|---|---|---|---|
| langchain4j tutorials, 541 KB | **2,441** (2,724) / 2,595 | **908** (1,319) / 1,081 | 1,543 / 1,231 | 81 / 80 | 2,554 / 1,872 |
| OpenTelemetry Java docs, 49 KB | **2,157** (3,033) / 2,769 | **68** (222) / 185 | 474 / 431 | 78 / 76 | **351** / 498 |
| langchain4j search engines, 6.5 KB | **685** (921) / 1,182 | 964 (1,211) / 749 | **983** / 1,062 | 67 / 64 | **263** / 471 |
| OpenTelemetry instrumentation changelog, 426 KB | **15,753** (16,703) / 18,317 | **572** (832) / 791 | 1,658 / 801 | 78 / 74 | 2,707 / 1,969 |

**naite wins 10 of 20**. With the cache turned off it wins 4 and ties 1. Two of these changes are noise, because
neither read uses the cache: the tie, the list at 49 KB, and the loss in reading any version at 6.5 KB, which took 1,094 that time.
We had set out to win all 20. It is slowest for old versions of a single large document, where many small differences have to be
applied one after another. The lists differ by 1 to 5 microseconds.

The cache helps because this benchmark reads the same 10 bundles over and over. The numbers in parentheses are the same
benchmark without the cache. We did not measure bundles that are read only now and then. At 541 KB and 426 KB, the text of 10
bundles takes about 10.6 and 8.1 MB by naite's own estimate, more than the 8 MB that the default leaves for reading. We did not
count hits, but the 99th percentile there is most likely a read whose text had to be decompressed again, and the median one that
had not:

| Reading the latest version, median | 541 KB | 49 KB | 6.5 KB | 426 KB |
|---|---|---|---|---|
| naite | 81 | 35 | 116 | 75 |
| naite, cache off | 959 | 170 | 196 | 521 |
| faster of JaVers and Envers | 843 | 150 | 122 | 588 |

Other programs were running on the machine, and we did not measure how much they disturbed whom. All contenders take turns in
short rounds. We ran the benchmark twice and show the first run, as we had decided before. Some times differ a lot between
the two, for everyone: saving at 426 KB took 3,140 / 3,813 in the second, and reading the latest version at 6.5 KB 90 / 79.
In the second run naite won 11, and 8 with the cache off. With the cache on, one of the 20 pairs changed sides, the list at 49 KB; with it off,
four did. The numbers without the cache moved a lot too: reading the latest version at 541 KB went from 1,319 to 2,879, and
saving at 49 KB from 3,033 to 520.

**Saving in parallel**, 16 connections and 64 bundles, compared with compressed JSON copies: naite saves 1.81 times as many
versions per second at 541 KB and 2.21 times at 49 KB, but only 0.73 times at 6.5 KB. With the cache off, when a save needs one
more round trip to the database, it is 1.69, 1.37 and 0.49 times.

### One document

Following the document that changed most often, 99th percentile in milliseconds, measured with the code of 0.5.0 on
2026-12-31. `versions` goes through the whole history, and `blame` stops once it knows who wrote every line. Next to it is what it takes only to read as many versions as each of the two needs, one by one and
without comparing them:

| History | Changed in | `versions(bundle, key)` / reading | `blame` / reading |
|---|---|---|---|
| langchain4j tutorials, 541 KB | 45 of 100 | **7.1** / 119 | **12.3** / 114 |
| OpenTelemetry Java docs, 49 KB | 6 of 100 | **0.5** / 20.7 | **0.5** / 9.9 |
| langchain4j search engines, 6.5 KB | 51 of 52 | **0.4** / 5.6 | **0.5** / 5.6 |
| OpenTelemetry instrumentation changelog, 426 KB | 100 of 100 | **16.5** / 105 | **25.0** / 106 |

The time grows with the number of versions between the one you start from and the one where the answer is. That is far for a
document that hardly ever changes among others that do. We saved 10,000 versions that each change one line, only one of them in that
document. `versions` and `blame` took 0.06 s and 0.05 s in a bundle of 9 documents, 0.17 s and 0.19 s with 27, and 0.46 s and 0.44 s with 227.
`./gradlew :bench:run --args="document"` runs this again.

Tests also cover 100,000 random versions compared byte by byte, 10,000 rounds of random damage to stored rows without one wrong answer, and
10,000 races of 32 writers for the same bundle. The versions and the blame of a document are compared with a much simpler
implementation in 10,000 random histories.

What we did not check: we planned to watch three developers who had never seen naite follow this page. That has not
happened. Instead, three AI agents that had never seen naite started from this page and built small applications. All
three succeeded, but they had to guess or look into the jar for some things, which are now explained above. Asked whether
they would use naite, one said yes and two said not yet, mostly because it is 0.x and was not on Maven Central then.
That says little about people, so if something here stopped you, [an issue](https://github.com/colamong/naite/issues)
helps.

## Limits

- **0.x.** The API may change in minor versions. What 0.1.0 stored stays readable.
- **Damage is found, not repaired.** If a document of the latest version is damaged, older versions up to the nearest full copy
  may be unreadable too, and a `save` that has to read the document fails with `CorruptedVersionException`.
  `naite.repair(bundle, version, documents, commit)` then saves the content you give it as a new version. The damaged one
  moves to the history like any other, retention included, but its text does not come back. The exception names the bundle in
  `bundle()`. A `NewerFormatException` is most likely not damage: a newer naite saved that version. Upgrade instead of repairing.
- **Not readable in SQL.** Documents are stored compressed, so `psql` shows bytes. Use naite to read them.
- **Vacuum matters.** A save replaces the latest documents, and PostgreSQL reclaims the old rows later. A bundle that is saved
  much faster than autovacuum runs takes more space: 1.7 to 22 times as much in our histories without any vacuum. The raw results
  include these sizes.
- **Clocks.** If a server with a clock far ahead saves once, `max-age` removes the versions after it late. Use `max-versions` too.
- **Native code.** Compression uses [zstd-jni](https://github.com/luben/zstd-jni), which has to support your platform.
- **Names stay.** Saving an empty bundle and pruning to one version removes all content, but the name of the bundle remains.
  Keep personal data out of bundle names.
- A document holds at most 16 MiB and a bundle 64 MiB. You can lower these limits but not raise them. Saving and pruning do not work at `SERIALIZABLE`.

## How it works

The latest version is stored as it is, compressed. When you save, the previous version becomes one row that says how to go
back from the new one, using zstd with the newer text as its dictionary. So reading the latest version applies no differences,
and removing old versions deletes rows without rewriting any other. Now and then a row holds a full copy, which limits how far
a read has to walk. *Naite* (나이테) is Korean for the rings of a tree: the newest is outside, and the past stays within.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md), and [SECURITY.md](SECURITY.md) for vulnerabilities. Licensed under
[Apache-2.0](LICENSE).
