# Raw results

Every full run is kept, including the ones that turned out worse. The numbers in the top-level README come from commit
`71e4c8e`. Its library code is the same as in 0.3.0:

| File | Measured |
|---|---|
| `2026-12-27-2024-versus.json` | size, against JaVers and Envers |
| `2026-12-27-2025-versus.json` | reading and comparing after removing old versions |
| `2026-12-27-2044-versus.json` | speed, against JaVers and Envers |
| `2026-12-27-2045-snapshot.json` | size, against JSON copies |
| `2026-12-27-2051-snapshot.json` | reading, against JSON copies |
| `2026-12-27-2053-snapshot.json` | reading with 100 and with 1,000 versions |
| `2026-12-27-2144-snapshot.json` | saving in parallel, against JSON copies |
| `2026-12-27-2204-versus.json` | speed again, only to see which comparisons change sides |

We decided before measuring that the README shows the first speed run. naite won 7 of the 20 comparisons in it and 8 in the
second. The README lists the 5 that changed sides.

## Discarded: 2026-12-27, 17:52 to 19:33

The eight files from `2026-12-27-1752-versus.json` to `2026-12-27-1933-versus.json` are not used. The benchmark and PostgreSQL
had inherited `MallocSpaceEfficient=1` from the application that started them. This macOS setting saves memory at the cost of
slower native allocation, which decompression needs on every read. naite won 6 and 3 of the 20 comparisons in the two speed runs.
We found it only because these results were worse than those of the day before.
Without the setting, the median time to read any version of the 6.5 KB bundle from memory fell from 94 to 39 microseconds. The
code from 2026-12-26 was just as slow with it. The benchmark and `scripts/pg-start.sh` now drop the setting.

## 2026-12-26

The README of 0.1.0 to 0.3.0 showed the numbers from commit `ee1a81e`: `2009`, `2010` and `2029-versus`, and `2010`, `2034`,
`2036` and `2127-snapshot`. naite won 8 of the 20 speed comparisons.

The earlier files are from commits before it. In those, JaVers and Envers still ran lookups on each save that they do not need,
so do not use their save times. naite won 7 of the 20 speed comparisons there. In `2026-12-26-1947-snapshot.json` one read missed
its goal, with 1.67 times the snapshot against an allowed 1.5. The final run of that day measured 1.16 for it.
