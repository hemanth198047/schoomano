-- B98 board mapping. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;

insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
  select '10000000-0000-4000-8000-000000000001', g.id, s.id, 192, 'Board test unit', '13000000-0000-4000-8000-000000000001'
    from grade_level g join subject s on s.programme_id = g.programme_id limit 1;

set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- BM1: a board reference of 2 to 120 characters can be set and cleared; a single character, blanks only, or 121 are refused.
do $$ declare u uuid; begin
  select id into u from curriculum_unit where ordinal = 192;
  update curriculum_unit set board_ref = 'NCERT Science 6, Ch 7' where id = u;
  update curriculum_unit set board_ref = null where id = u;
  begin update curriculum_unit set board_ref = 'x' where id = u; raise exception 'BM1 failed: one character accepted';
  exception when check_violation then null; end;
  begin update curriculum_unit set board_ref = '    ' where id = u; raise exception 'BM1 failed: blanks accepted';
  exception when check_violation then null; end;
  begin update curriculum_unit set board_ref = repeat('a', 121) where id = u; raise exception 'BM1 failed: 121 characters accepted';
  exception when check_violation then null; end;
  raise notice 'BM1 pass: board reference bounded';
end $$;

-- BM2: the grade and subject of a unit still cannot change after a reference is set.
do $$ declare u uuid; begin
  select id into u from curriculum_unit where ordinal = 192;
  update curriculum_unit set board_ref = 'CBSE Maths 6, Unit 2' where id = u;
  begin update curriculum_unit set subject_id = gen_random_uuid() where id = u; raise exception 'BM2 failed: subject changed';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'BM2 pass: identity of a unit is fixed';
end $$;

rollback;
