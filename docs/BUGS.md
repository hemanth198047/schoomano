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
| BUG-007 | Mutation spot-check (library permission removed) | Medium (test gap) | The blind sweep used random ids, so a removed permission check still gave "not found", and it accepted any empty list from a person with no role. A removed check on the library list was not caught by the sweep. | The sweep now uses the real campus, year, child, class and programme ids for the role-less pass, and only eight named endpoints (own notices, own timetable, campuses the caller may see, and similar) may answer; each must answer an empty list. The library mutant is now caught. | Fixed |
| BUG-008 | Probe of the whole suite as a teacher and a guardian | Medium | Any staff member who could read a child's academic record (for example a teacher) could press "acknowledge" on that child's homework, which records that a parent has seen it. | Acknowledging now needs an active guardian link with academic access; staff get "not found". Tests added for a teacher and an administrator. | Fixed |
| BUG-009 | Browser run (Chrome, real backend, four people) | Medium | The Support, Settings and Admissions pages opened for people with no access, called endpoints that refused them, and showed error alerts or an endless "Loading…". | Each page now checks the person's role first and shows "Not available" without calling the server. Tests added for a teacher and a guardian. | Fixed |
| BUG-010 | Mutation testing (a permission check removed one at a time) | Medium (test gap) | Of 57 different permission lines tried (one removed at a time, over several rounds), about 30 were not caught by the tests on the first pass. Examples: role grant and end, fee plans, late fees, chart of accounts, vaccinations, imports list, budgets, admission steps and waitlist leave, library renew, outing return, assessment lock, notice templates and notice files, counsellors, timetable status and substitution cancel, household leave, adding guardians, workflow inbox, student work download, credit note, leave request chain, hostel roll call, custom role edit, maintenance photo download, merge lookup. | A refusal test was added for each, using a real record and, where it matters, a control showing the right person succeeds. Each was re-run against the whole suite and is now caught by a test that names it, except three that stay uncovered (see limits). | Fixed |
| BUG-011 | Full suite, reverse order | Low (test) | My new test used staff ids that two older tests already used, so the older tests failed only in some orders. | Own ids used. All three orders pass. | Fixed |
| BUG-012 | Browser run | Low | The menu listed all 33 destinations for every person; pages they cannot use showed "Not available". | The menu now leaves out role-restricted pages for people who cannot use them (custom roles see them all). A test keeps the menu table in step with each page's own rule. Browser run repeated: Ravi, Meera and Farah see shorter menus. | Fixed |
| BUG-013 | Browser run | Info | The browser console shows refused (404) calls: a guardian's child health summary while the school has not switched it on, and the safeguarding list for people who are not the lead. Nothing is shown on screen for them. | By design: the server refuses and the page handles it quietly. | Closed |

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
| 9 | Web: 349 tests, typecheck, lint, format, build; mobile: 73 tests | Pass (before the BUG-009 gates) |
| 10 | Whole-suite probe: every signed-in request replayed as a person with no role and as a person of another school | Everything refused except own-data endpoints (named in the sweep); BUG-008 found |
| 11 | Mutation testing: 57 of the 557 permission lines in controllers (about 10 percent), one removed at a time, whole suite on the survivors | All caught now except three (see limits) |
| 12 | Browser run: real backend, built web, four people, every menu page; attendance change saved and still there after a fresh sign-in; fee payment recorded through the screen and balance updated | BUG-009 found and fixed |
| 13 | Full backend suite (171 unit, 215 integration including the sweep) in alphabetical, reverse and random order | Pass (BUG-011 fixed on the way) |
| 14 | Web: full check after the page gates | Pass |

## Known limits of this testing (stated plainly)

- Everything above ran against a local PostgreSQL 16 and in CI; no real SMS, sign-in provider, payment gateway, push, GPS, mail, object storage or AI service was exercised, because none exists to test against yet.
- No real-device run, no native Hindi review, no pilot school, no lawyer review: these need people outside this repository.
- Mutation testing is a sample: 57 of 557 permission lines (about 10 percent). Three survivors are not pinned by a test, and each has a second check behind it, so removing it changes the answer but not who gets in: Student guardian-relationship edit (404 would become 403 for someone who cannot read the child), Learning lesson-plan edit (the author check follows), Procurement receipts (the requester check follows). The other 500 lines are covered by the access sweep and the whole-suite probe, not one test each.
- The blind access sweep allows an empty list only on eight named endpoints.
- Browser run was headless Chrome with development sign-in. The backend jar used in it was built before the homework acknowledge fix (that fix is covered by the integration test).
- Web test coverage is still lower on CertificateButton and ReportCardsView; TransportPage, StudentSupportPage and AcademicManage now have form and error tests.
- The payment webhook is tested with the sandbox gateway's signature (good, forged and missing); a real gateway's signature format is not verified.
