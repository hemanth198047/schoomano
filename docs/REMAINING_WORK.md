# Remaining work that is code only

Everything left that can be finished by building, in the order to do it. Items that need an outside party are at the end and are
not part of this list. Size: S under a day, M a few days, L about a week or more. Each item follows the usual slice: database, API,
web (mobile where useful), tests, docs, CI. The detail for each module is in its "Missing" list in `IMPLEMENTATION_STATUS.md`.

## Wave A. What a pilot school asks for in the first month
1. **M01 office screens** (M): ~~end a person's sessions~~ (done, B58), ~~parents' own session list~~ (B60), ~~invitations~~ (B138, linking is tested with dev sign-ins only), ~~custom roles screen~~ (B140).
2. **M03 student records** (M): ~~sibling and household screens~~ (B139), merge of duplicate students, ~~documents~~ (done, B59).
3. **File ~~attachments~~ (B166), once** (L): student documents (B59), compliance evidence (B85), lesson plans (B100) and support cases (B101) use it so far, with one shared check (`UploadedFile`) that now includes a ~~virus-scan hook~~ (B100; only a pass-through scanner, a real one needs a scanning service); still to do per module: ~~M07~~ (B100), ~~M08, M15~~ (B163), M10, M11, ~~M13~~ (B166), M16, M26, plus a virus-scan hook and per-school storage choice. Original note: student documents (B59) are the first user, with the upload rules in `UploadRules` and files stored in the database beside the record; the other modules still need their own tables and screens on the same rules. One upload service (size and type limits, virus-scan hook, per-school storage, access through the same policy as the record). Needed by M03, M07, M08, M10, M11, M15, M16, M24, M26. Do this before the modules that use it.
4. **M06 attendance** (M): ~~class-teacher assignment~~ (B62, B65), ~~per-period attendance~~ (B141), ~~the late threshold applied automatically~~ (B63), ~~guardian view of attendance~~ (B141), ~~reports~~ (B64, B65).
5. **M09 report cards** (L): ~~term weighting~~ (B158; no published annual card), ~~comments~~ (B66) and ~~co-scholastic grades~~ (B142), ~~rank and class average~~ (B66, B67), PDF report cards (the web card prints or saves as PDF from the browser, B142; no server-made PDF), ~~marks import~~ (B143, paste from a spreadsheet), ~~campus override of the grade scale~~ (B143), ~~guardian report cards on web~~ (B142), teacher-to-class assignment (lesson log only, B95; homework and marks still open to any teacher), ~~plan picker on the lesson log~~ (B95).
6. **M14 fees** (L): ~~fee head screen, single-invoice issue on web~~ (done, B68), ~~fee plans per grade~~ (B111), ~~concessions~~ (B112), ~~instalments~~ (B120, class issue only), ~~late fees~~ (B119), ~~refunds~~ (B123), ~~credit notes~~ (B145), ~~PDF receipts~~ (B124), ~~ledger export~~ (B121). ~~Expiry job for stale pending payments~~ (done, B71). (The payment gateway itself is outside.)
7. **M13 notices** (M): ~~quiet hours as a school setting~~ (done, B69, B70), target by ~~programme~~ (B136) or ~~household~~ (B149), SMS only for parents without the app, ~~scheduled sends~~ (B114), ~~attachments~~ (B166, B170 on scheduled notices), ~~templates~~ (B110), ~~read receipts for staff~~ (B109), ~~consent preferences per parent~~ (B154). (Real SMS and push delivery are outside.)
8. **M12 health** (M): ~~medication schedules and consent~~ (B131), ~~vaccination records~~ (B72, B73), ~~screening records~~ (B129), ~~parent-supplied forms~~ (B147), ~~notify guardians from a visit~~ (B74), guardian view of own child, trip and transport flag views.

## Wave B. Running the school day to day
9. **M05 timetable** (M): ~~room clash screen~~ (the Timetable page already lists teacher and room clashes in words and blocks publishing), ~~bulk timetable import~~ (B75), ~~period swaps~~ (B137), ~~Saturday-only schedules~~ (B146).
10. **M16 HR** (L): ~~half-day leave, holiday calendar in the day count~~ (B76), ~~carry-forward~~ (B132), ~~leave linked to substitutions~~ (B148), ~~staff attendance~~ (B151), ~~exit workflow, contracts~~ (B159), ~~contract documents~~ (B163), ~~edit after leaving~~ (B172); ~~payroll records~~ (B167), ~~payslips~~ (B172).
11. **M15 finance** (L): ~~goods received, partial payments~~ (B152), ~~purchase orders as documents, quotes and comparison~~ (B173), ~~ledger, bank reconciliation, consolidated totals~~ (B174; still open: a true double-entry journal and editable chart of accounts), ~~budget carry-over~~ (B162), ~~vendor edit screen~~ (B78).
12. **M17 transport** (M): ~~guardian boarding notices~~ (B77), ~~edit routes and vehicles~~ (B104, B107), ~~reorder stops~~ (B105), ~~fees linkage~~ (B155), ~~authorised pick-up adults~~ (B130), ~~incident log~~ (B128), ~~driver and vehicle documents~~ (B135). (GPS tracking needs hardware, outside.)
13. **M18 co-curricular** (M): ~~fixtures~~ (B144), ~~house points~~ (B127), ~~achievements (B80)~~ and certificates, ~~house leaders~~ (B156), per-activity leaders, ~~certificates~~ (B177), ~~waiting lists~~ (B134), ~~activity fees~~ (B150), parent consent, ~~edit activity (B81)~~, ~~participation report~~ (B153).
14. **M19 trips** (M): ~~invoice the trip fee~~ (B79), ~~signed consent and medical declaration~~ (B157), ~~risk assessment, staff ratio, notices when consent is missing, emergency contacts on the day~~ (B125), ~~reports~~ (B177).
15. **M21 facilities and visitors** (S): ~~assign a request to a person, tell the reporter when resolved~~ (B83); ~~gate passes~~ (B126), ~~weekly recurring bookings~~ (B113), ~~booking approval~~ (B122), ~~room equipment~~ (B115), ~~photos on requests~~ (B117), ~~planned maintenance~~ (B118), ~~visitor ID checks~~ (B108), ~~group guests~~ (B177), recurring guests, ~~reminders to the host~~ (B177, pressed by a person), ~~notice when a visitor leaves~~ (B106).
16. **M24 compliance** (M): ~~evidence attachments~~ (B85), ~~reminders and escalation~~ (B93), ~~group view~~ and ~~evidence pack export~~ (B84), ~~owner as a linked person~~ (B94), mobile screen. (Retention schedules and data-subject-request workflows wait on D7.)

## Wave C. Teaching and learning
17. **M07 curriculum** (M): ~~lesson plans~~ (B91), ~~schemes of work~~ (B96), resources, ~~board mapping~~ (B98), ~~edit, reorder and remove units~~ (B82). (A syllabus belongs to a grade, not to a year, so there is nothing to copy to the next year.)
18. **M08 learning delivery** (L): ~~homework status per child with comments~~ and ~~parent acknowledgement~~ (B86); children uploading their work and marks (needs item 3), resources, ~~lesson log linked to the timetable~~ (B92), ~~teacher-to-class assignment~~ (B95 lesson log, B97 homework and assessments).
19. **M10 student support** (M): ~~counsellor role~~ (B99), ~~teachers raising a concern~~ (B87), ~~referrals~~ (B99), ~~a notice to the counsellor and accept/decline~~ (B102), ~~sharing with guardians~~ (B165), ~~support plans with goals~~ (B90), ~~overdue-review alerts~~ (already flagged on cases), break-glass for outside roles.
20. **M11 safeguarding** (M): ~~case team assignment~~ (B89), ~~break-glass screen and emergency-access request from the screen~~ (B165), ~~external referrals~~ (B88), ~~rules for telling guardians, other incident types~~ (B175). (Retention and deletion rules wait on D7.)
21. **M02 admissions** (L): public enquiry form, ~~follow-up tasks~~ (B133), ~~entrance tests and interviews~~ (B161), documents, ~~waitlist and sibling rules~~ (B169), ~~application fees~~ (B168), offers by message, public enquiry form, ~~source and conversion reports~~ (B160), offer by message.

## Wave D. Platform and decisions
22. **M26 workflow** (L): routing by amount or condition, parallel and any-of approvals, delegation, repeating reminders, escalation to a named person, more kinds of linked request, triggers and automations (last).
23. **M25 analytics** (M): ~~assessment figures, trends, campus comparison, CSV export, saved views, threshold lists~~ (B171), ~~homework, admissions, staff and leave figures, hiding small groups~~ (B164), mobile screen; still open: pushing alerts to people, charts, scheduled reports.
24. **M27 integration** (M): close the DNS rebinding gap in the webhook client, ~~replay of old deliveries~~ (B176), per-key scope, rate limits, usage log, move older idempotency keys onto the common filter, campus-specific endpoints.
25. **M30 operations** (M): support-staff identity management, a platform-side console for support, dashboards and metrics, the alert channels' code (sending waits on providers).
26. **Mobile staff screens** (L): the web-only staff features that make sense on a phone, chosen after Wave A.
27. **Spring Boot 3.5 to 4.0** (L): after all feature work, so the upgrade is done once.

## Not on this list (needs an outside party)
Real SMS provider and DLT; staff sign-in provider; payment gateway and merchant onboarding; push notification accounts; GPS hardware;
the lawyer's review (D7) and everything that depends on it (audit, safeguarding and compliance retention, data-subject requests);
real phone, Windows and macOS runs; native review of Hindi and State-language text; the pilot school. Deferred by decision:
M20 library, M22 food, M23 hostel, M28 AI.
