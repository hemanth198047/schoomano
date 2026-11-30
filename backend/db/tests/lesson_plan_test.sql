-- B91 lesson plans. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.unit() returns uuid language sql as $$
  select id from curriculum_unit limit 1 $$;
create function pg_temp.plan(u uuid, per int default 2) returns uuid language sql as $$
  insert into lesson_plan (tenant_id, unit_id, title, objectives, periods, author_id)
  values ('10000000-0000-4000-8000-000000000001', u, 'Fractions on a number line', 'Place fractions on a line', per, '13000000-0000-4000-8000-000000000002')
  returning id $$;

-- LP1: periods are 1 to 20, and a unit has at most 20 plans.
do $$ declare u uuid; begin
  reset role;
  insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
    select '10000000-0000-4000-8000-000000000001', g.id, s.id, 190, 'Plan test unit', '13000000-0000-4000-8000-000000000001'
      from grade_level g join subject s on s.programme_id = g.programme_id limit 1 returning id into u;
  set local role schoomano_app;
  begin perform pg_temp.plan(u, 0); raise exception 'LP1 failed: 0 periods accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.plan(u, 21); raise exception 'LP1 failed: 21 periods accepted';
  exception when check_violation then null; end;
  for i in 1..20 loop perform pg_temp.plan(u); end loop;
  begin perform pg_temp.plan(u); raise exception 'LP1 failed: a 21st plan accepted';
  exception when check_violation then null; end;
  raise notice 'LP1 pass: periods and plan count are limited';
end $$;

-- LP2: wording can be revised, but the unit and author never change.
do $$ declare u uuid; p uuid; begin
  reset role;
  select id into u from curriculum_unit where ordinal = 190;
  set local role schoomano_app;
  delete from lesson_plan where unit_id = u;
  p := pg_temp.plan(u);
  update lesson_plan set title = 'Fractions, second try', periods = 3 where id = p;
  begin update lesson_plan set author_id = '13000000-0000-4000-8000-000000000004' where id = p; raise exception 'LP2 failed: author changed';
  exception when check_violation or insufficient_privilege then null; end;
  begin update lesson_plan set unit_id = pg_temp.unit() where id = p; raise exception 'LP2 failed: unit changed';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'LP2 pass: plans are revised, never moved';
end $$;

rollback;
