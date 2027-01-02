# Changelog

Before 1.0, minor versions may change the API. Every version reads what earlier versions stored, starting with 0.1.0.

## 0.6.0 (not released yet)

- [example-langchain4j](example-langchain4j) keeps the skills of a LangChain4j agent in naite and restores one of them. It is not
  published, and the library has not changed.

## 0.5.0 (2026-12-31)

- `naite.versions(bundle, key)` lists the versions that added, changed or removed one document, all at once or page by page.
- `naite.blame(bundle, key, version)` tells for each line of a document which version wrote it. Both work with everything that
  is already stored, from 0.1.0 on. The tables and the format are the same.
- `lines()` and `toUnifiedDiff()` first pair the lines that both texts start with, then those that both end with, and compare only
  the rest. Where the same line occurs several times, such as an empty one, another of them may count as changed than in 0.4.0.
- `DocumentNotFoundException` is a new kind of `NaiteException`. A `switch` that lists every kind needs one more case.
- For storages of your own: `history` is new and reads the rows of old versions in parts. It works without your doing anything, but
  then each version costs one more `load`.

## 0.4.0 (2026-12-31)

- Saving takes one round trip to the database instead of two if this server read or saved the latest version before, and reading
  the latest version again neither sends nor decompresses documents. `naite.head-cache`, or `headCacheBytes` on the builder, sets
  how much memory this may use: 16 MB unless you change it, and `0` turns it off. The database still checks every save and every
  read, so several servers can share the same bundles. Inside a transaction of the caller, only decompressing is saved.
- Damage in the rows of the latest version is found when they are decompressed. While a server still remembers that version, it
  goes on returning the right text without looking at them, and a save looks only at the rows of the documents that it changes.
- For storages of your own: `ContentHint.stored()` asks for what is stored, `withHeadCache` and `forget` are new and do nothing
  unless you implement them, and `write` may run its function more than once.
- `NaiteProperties` of the starter has one more parameter in its constructor. That matters only if you call it yourself.
- GitHub attests which commit and workflow built the jars. [SECURITY.md](SECURITY.md) shows how to check it.

## 0.3.0 (2026-12-27)

- `naite.diff(before, after)` compares any two maps of documents, so you can show what a draft changes before you save it.
- `maxDocumentBytes` and `maxBundleBytes`, or `naite.limits.document-size` and `naite.limits.bundle-size`, lower the limits of
  16 MiB and 64 MiB. They apply to saving and comparing. What is stored already stays usable.
- **Breaking:** `BundleDiff` has no `before()` and `after()` any more. They repeated the versions that you had passed to
  `Naite.diff`. If you made one yourself, write `new BundleDiff(changes)` instead of `new BundleDiff(1, 2, changes)`.
- **Breaking:** `keep-last` is called `max-versions`: `Retention.maxVersions(100)` instead of `Retention.keepLast(100)`,
  `andMaxVersions` instead of `andKeepLast`, and `naite.retention.max-versions` instead of `naite.retention.keep-last`. It
  does the same as before. The starter fails while the old property is set, instead of ignoring it. `Retention` also has
  `maxVersions()` and `maxAge()` instead of `count()` and `age()`.
- `min-versions`, or `andMinVersions(10)`, keeps the newest versions even if `max-age` has passed, so that you can still go
  back several versions in a document that had been left alone for long. It is off unless you set it.
- **Retention by age keeps more.** The age of a version now counts from the save that replaced it, not from its own save. Before,
  changing a document that had been left alone for longer than the age removed the version you had just replaced, so you could
  not go back. Old versions stay longer than before, by the time that they were the latest.
- `naite.retention.max-age` without a unit counts days. Before, `90` meant 90 milliseconds and removed nearly everything. Write
  `90ms` if you want that.
- Reading a version that was lost from the middle of the history throws `CorruptedVersionException`. Before, it looked like a
  version that never existed.
- `NewerFormatException` tells you that a newer naite saved a version in a format this one does not know. Before, that would
  have looked like damage, and repairing it would have been wrong. The format itself has not changed.
- Exceptions say what they are about: `bundle()` on all of them, `version()` on `VersionNotFoundException`, and the key of a
  document that is too long or not valid text. They still never contain the text.
- `toString()` of `Snapshot`, `BundleDiff` and `Changes` shows keys and no text, so that whole documents do not end up in a log.
- `BundleDiff` and `LineChange` copy what they are given, and `Snapshot` and all results of a comparison refuse `null`.
- Creating a bundle and pruning each take one round trip to the database instead of three. Asking for a version that does not
  exist no longer reads the documents of the bundle.
- Removing or renaming many documents in one save takes time in proportion to their number: 0.1 s instead of 0.55 s for
  renaming 20,000 small documents.
- **Breaking, for storages of your own:** the function that `write` gets returns the `HeadUpdate`, and `WriteSession.apply` is
  gone. So a storage writes only after everything has worked. `HeadUpdate` has `added` and `changed` instead of `upserts`,
  and it carries the `Cutoff`: naite has turned the `Retention` into two counts and a time already. `prune` gets a `Cutoff` too,
  and `bundles` has to be implemented.
- Comparing large documents that differ a lot takes milliseconds instead of seconds: 10 ms instead of 2.3 s for 20,000 lines
  in another order. Where two documents differ in very many places, more lines than necessary may count as changed.
- **Breaking:** the constructors of `NaiteProperties` and `NaiteProperties.Retention` in the starter take the new settings
  too. This only matters if you call them yourself.
- naite no longer depends on `java-diff-utils`.

The tables and the format are the same as in 0.1.0.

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
