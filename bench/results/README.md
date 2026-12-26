# Raw results

Every full run is kept, including the ones that turned out worse. The numbers in the top-level README come from commit
`ee1a81e`:

| File | Measured |
|---|---|
| `2026-12-26-2009-versus.json` | size, against JaVers and Envers |
| `2026-12-26-2010-versus.json` | reading and comparing after removing old versions |
| `2026-12-26-2029-versus.json` | speed, against JaVers and Envers |
| `2026-12-26-2010-snapshot.json` | size, against JSON copies |
| `2026-12-26-2034-snapshot.json` | reading, against JSON copies |
| `2026-12-26-2036-snapshot.json` | reading with 100 and with 1,000 versions |
| `2026-12-26-2127-snapshot.json` | saving in parallel, against JSON copies |

The earlier files are from commits before it. In those, JaVers and Envers still ran lookups on each save that they do not need,
so do not use their save times. naite won 7 of the 20 speed comparisons there and 8 in the final run: several are so close that
they change sides between runs. In `2026-12-26-1947-snapshot.json` one read missed its goal, with 1.67 times the snapshot against
an allowed 1.5. The final run measured 1.16 for it.
