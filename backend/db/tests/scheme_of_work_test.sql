-- B96 scheme of work. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;

insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
  select '10000000-0000-4000-8000-000000000001', g.id, s.id, 191, 'Scheme test unit', '13000000-0000-4000-8000-000000000001'
    from grade_level g join subject s on s.programme_id = g.programme_id limit 1;

set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- SW1: planned periods are 1 to 100 or cleared, and a term from another programme is refused.
do $$ declare u uuid; foreign_term uuid; begin
  select id into u from curriculum_unit where ordinal = 191;
  update curriculum_unit set planned_periods = 12 where id = u;
  update curriculum_unit set planned_periods = null where id = u;
  begin update curriculum_unit set planned_periods = 0 where id = u; raise exception 'SW1 failed: zero periods accepted';
  exception when check_violation then null; end;
  begin update curriculum_unit set planned_periods = 101 where id = u; raise exception 'SW1 failed: 101 periods accepted';
  exception when check_violation then null; end;
  select t.id into foreign_term from academic_term t, curriculum_unit c join grade_level g on g.id = c.grade_level_id
   where c.id = u and t.programme_id <> g.programme_id limit 1;
  if foreign_term is not null then
    begin update curriculum_unit set term_id = foreign_term where id = u; raise exception 'SW1 failed: term of another programme accepted';
    exception when check_violation then null; end;
  end if;
  raise notice 'SW1 pass: periods bounded, terms must match the programme';
end $$;

-- SW2: the grade and subject of a unit still cannot change.
do $$ declare u uuid; begin
  select id into u from curriculum_unit where ordinal = 191;
  begin update curriculum_unit set subject_id = gen_random_uuid() where id = u; raise exception 'SW2 failed: subject changed';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'SW2 pass: identity of a unit is fixed';
end $$;

rollback;
