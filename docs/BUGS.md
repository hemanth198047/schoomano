# Bug register (final testing phase, started 2026-12-24)

Every defect found during final testing is listed here, with where it was found, what it was, and how it was fixed. A bug is
closed only when the test that found it passes and the full suite is green. Severity: **High** (wrong access or lost/incorrect data),
**Medium** (wrong behaviour a person would notice), **Low** (test-only, cosmetic, or documentation).

| ID | Found by | Severity | Problem | Fix | Status |
|---|---|---|---|---|---|
| BUG-001 | Full IT run, filesystem order | Low (test) | `StudentMergeApiIT` added guardian links to seeded student Anaya, so `StudentApiIT` saw 3 guardians instead of 2 when it ran later. | Merge test now uses its own students and guardians. | Fixed |
| BUG-002 | Full IT run, filesystem order | Low (test) | `HealthApiIT` counted audit rows for Anaya's record as absolute numbers, so any other test touching that record broke it. | Counts are now changes from a starting count. | Fixed |
| BUG-003 | Full IT run, filesystem order | Low (test) | `RouteFeeApiIT` assumed Anaya had no transport route, but `TransportApiIT` leaves her on one when it runs first. | The test ends any active route for her before it starts. | Fixed |
| BUG-004 | Full IT run, reverse order | Low (test) | `GuardianHealthApiIT` and `StudentMergeApiIT` linked new children to the seeded guardian Meera, so `StageAApiIT` saw extra children. | Both now use their own guardians. | Fixed |
| BUG-005 | Blind access sweep (`AccessSweepApiIT`) | Medium | 15 file-upload and import endpoints answered HTTP 500 instead of a 4xx when the request had the wrong content type or was oversized. | `ApiExceptionHandler` now keeps framework client errors as 4xx (413 for too-large uploads); only real failures stay 500. | Fixed |
| BUG-006 | CI on the pushed testing commit | Low (test) | `FoodPage.test.tsx` had a type error (an array element that may be undefined) that only the full typecheck sees; I had run the new web tests singly. | Fixed the line; the full web check (format, lint, typecheck, tests, build) is now run before every push. | Fixed |

## Test runs

| Run | What | Result |
|---|---|---|
| 1 | Full backend suite (209 integration tests plus unit tests) against a local PostgreSQL 16, filesystem order | 3 failures (BUG-001 to 003) |
| 2 | Same, reverse alphabetical | 1 failure (BUG-004) |
| 3 | Full suite, alphabetical, reverse alphabetical and two random orders after the fixes | All pass (171 unit, 209 integration) |
| 4 | Same with the blind access sweep added (210 integration), random order | Pass |
| 5 | Endpoint coverage from recorded requests: 591 endpoints, 21 never called, 37 never answered 2xx | Gaps found |
| 6 | Success and refusal tests added for every gap (file lists, contract and exit steps, trip removals, booking series rejection, year close, grades, subjects, fee waiver, payroll removal, imports, AI discard, hostel room change, support shares); full suite in random order | Pass; every one of the 591 endpoints now answers 2xx in at least one test (171 unit, 211 integration plus the access sweep) |
| 7 | All 136 database tests on a freshly migrated database; every one wired once in CI | Pass |
| 8 | Mutation spot-check: one permission check removed from the library list | Caught by `LibraryApiIT` (the blind sweep alone did not, because that endpoint answers an empty list to a person with no role, which the sweep allows) |
| 9 | Web: 349 tests, typecheck, lint, format, build; mobile: 73 tests | Pass (line coverage 86% before the last three test files) |

## Known limits of this testing (stated plainly)

- Everything above ran against a local PostgreSQL 16 and in CI; no real SMS, sign-in provider, payment gateway, push, GPS, mail, object storage or AI service was exercised, because none exists to test against yet.
- No real-device run, no native Hindi review, no pilot school, no lawyer review: these need people outside this repository.
- The blind access sweep treats an empty list answer for a person with no role as acceptable, so endpoint-specific tests carry the proof for those.
