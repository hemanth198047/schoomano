-- B96 scheme of work (M07): when in the year each syllabus unit is meant to be taught, and how many periods it needs.
--  * A unit already has an optional term; it now also has an optional planned number of periods (1 to 100).
--  * Both are set together by the curriculum managers; clearing them is allowed. Nothing else about a unit changes.

alter table curriculum_unit add column planned_periods integer
  check (planned_periods is null or planned_periods between 1 and 100);

grant update (planned_periods) on curriculum_unit to schoomano_app;
