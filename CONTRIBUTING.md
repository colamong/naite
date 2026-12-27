# Contributing

Bug reports with a failing test are the most useful thing you can send. Before a larger change, please open an issue:
the storage format and the scope of 0.x are settled in [docs/design.md](docs/design.md) (Korean).

## Build and test

You need JDK 21 and PostgreSQL 16 or later.

```bash
export NAITE_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/naite NAITE_TEST_JDBC_USER=naite NAITE_TEST_JDBC_PASSWORD=naite
./gradlew build                 # about a minute
./gradlew :naite:test -Pfull    # 100,000 random versions, 10,000 damaged rows, 10,000 races
scripts/check-quickstart.sh     # an empty Spring Boot project against the artifacts you built
```

Tests that need the database fail when `NAITE_TEST_JDBC_URL` is not set. Add `-PskipDb` to skip them. On macOS with Homebrew,
`scripts/pg-start.sh` starts a private PostgreSQL in `build/pg` and prints the variables.

## Rules

- A bug fix starts with a test that fails.
- What naite wrote once, every later version must read. `FormatV1Test` guards that.
- Code that was compiled against the last release must still run. `./gradlew checkApi` compares the public API, and is part of
  `check`. Before 1.0 a minor version may break it, if CHANGELOG.md says how to change your code.
- naite never puts the content of a document into an exception message.
- A change that claims to be faster or smaller comes with numbers from the benchmarks:

```bash
./gradlew :bench:run --args="snapshot"    # against full copies of each version
./gradlew :bench:run --args="versus"      # against JaVers and Hibernate Envers
```

They use the database of the variables above and 8 GB of heap, and clone public repositories into `bench/data` the first
time. Add `--quick` to see whether they work; those numbers mean nothing.
