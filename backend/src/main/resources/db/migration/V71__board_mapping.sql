-- B98 board mapping (M07): where a syllabus unit sits in the board's own syllabus, as the board names it
-- (for example "NCERT Science Class 6, Chapter 7"). Free text of 2 to 120 characters, or empty. The curriculum managers set it
-- together with the term and periods; nothing else about a unit changes.

alter table curriculum_unit add column board_ref text
  check (board_ref is null or char_length(btrim(board_ref)) between 2 and 120);

grant update (board_ref) on curriculum_unit to schoomano_app;
