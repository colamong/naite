# Changelog

Before 1.0, minor versions may change the API. Every version reads what earlier versions stored, starting with 0.1.0.

## 0.2.0 (2026-12-27)

- `Naite.repair` saves a new version when the latest one is damaged. Before, a bundle could reach a state in which every save failed.
- `Naite.bundles` lists the names of the bundles, so that all of them can be pruned.
- `on(connection)` works in memory. It ignores the connection, and a rollback does not undo a save.
- **Breaking:** `Retention` is an interface. `Retention.keepLast(100).maxAge(age)` used to compile and drop the count; now it
  does not compile. Write `Retention.keepLast(100).andMaxAge(age)`. `new Retention(...)` is gone. Compile your code again
  when you upgrade.
- The first example in the README removed a document without saying so.

The tables and the format are the same as in 0.1.0.

## 0.1.0 (2026-12-26)

First release. It is not on Maven Central, only in the repository `https://colamong.github.io/naite/maven`.

- Save a bundle of text documents as a whole or as changes, with an optimistic version check.
- Read, list, compare and restore versions. Comparison works line by line and exports unified diffs.
- Retention by count, by age, or both. Pruning only deletes rows.
- Storage in PostgreSQL 16 or later, or in memory for tests.
- Spring Boot starter for Spring Boot 4.1 and 4.2 that takes part in `@Transactional` methods.
