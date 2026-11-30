-- B82 curriculum units: edit, move and remove. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.grade() returns uuid language sql as
  $$ select g.id from grade_level g join programme p on p.id = g.programme_id where p.code = 'CBSE-K12' and g.code = 'G5' $$;
create function pg_temp.unit(ord int, prog text default 'CBSE-K12') returns uuid language sql as $$
  insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
  values ('10000000-0000-4000-8000-000000000001', pg_temp.grade(),
          (select s.id from subject s join programme p on p.id = s.programme_id where p.code = prog and s.code = 'ENG'),
          ord, 'Unit ' || ord, '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- CE1: title, outcomes and position change; grade and subject do not; the 200 limit holds for new units.
do $$ declare u uuid; v uuid; begin
  u := pg_temp.unit(1); v := pg_temp.unit(2);
  update curriculum_unit set title = 'Renamed', outcomes = 'Read aloud' where id = u;
  begin update curriculum_unit set subject_id = (select s.id from subject s where s.code = 'SCI' limit 1) where id = u;
    raise exception 'CE1 failed: subject changed';
  exception when check_violation or insufficient_privilege then null; end;
  begin update curriculum_unit set grade_level_id = (select g.id from grade_level g where g.code = 'G6' limit 1) where id = u;
    raise exception 'CE1 failed: grade changed';
  exception when check_violation or insufficient_privilege then null; end;
  begin update curriculum_unit set term_id = gen_random_uuid() where id = u;
    raise exception 'CE1 failed: unknown term accepted';
  exception when check_violation or foreign_key_violation then null; end;
  -- swap through a spare number
  update curriculum_unit set ordinal = 1000 where id = u;
  update curriculum_unit set ordinal = 1 where id = v;
  update curriculum_unit set ordinal = 2 where id = u;
  if (select ordinal from curriculum_unit where id = u) <> 2 or (select ordinal from curriculum_unit where id = v) <> 1 then
    raise exception 'CE1 failed: swap'; end if;
  begin perform pg_temp.unit(201); raise exception 'CE1 failed: unit 201 accepted';
  exception when check_violation then null; end;
  raise notice 'CE1 pass: units can be edited and swapped within their grade and subject';
end $$;

-- CE2: an uncovered unit can be removed; a covered one cannot.
do $$ declare u uuid; v uuid; sec uuid := md5('section-CBSE-K12-5-A')::uuid; begin
  u := pg_temp.unit(3); v := pg_temp.unit(4);
  insert into unit_coverage (tenant_id, class_section_id, unit_id, covered_on, recorded_by)
    values ('10000000-0000-4000-8000-000000000001', sec, v, current_date, '13000000-0000-4000-8000-000000000001');
  delete from curriculum_unit where id = u;
  begin delete from curriculum_unit where id = v; raise exception 'CE2 failed: covered unit removed';
  exception when foreign_key_violation then null; end;
  raise notice 'CE2 pass: only an uncovered unit can be removed';
end $$;

rollback;
