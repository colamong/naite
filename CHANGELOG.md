# Changelog

Before 1.0, minor versions may change the API. Every version reads what earlier versions stored, starting with 0.1.0.

## 0.1.0 (2026-12-26)

First release.

- Save a bundle of text documents as a whole or as changes, with an optimistic version check.
- Read, list, compare and restore versions. Comparison works line by line and exports unified diffs.
- Retention by count, by age, or both. Pruning only deletes rows.
- Storage in PostgreSQL 16 or later, or in memory for tests.
- Spring Boot starter for Spring Boot 4.1 and 4.2 that takes part in `@Transactional` methods.
