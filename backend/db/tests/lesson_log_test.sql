-- B92 lesson log. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;

create temp table fx as
  select s.id as sec, sub.id as subj, p.id as per,
         (select id from period b where b.campus_id = p.campus_id and b.is_break limit 1) as brk,
         (select id from period o where o.campus_id <> p.campus_id limit 1) as other_campus_period
    from class_section s
    join grade_level g on g.id = s.grade_level_id
    join programme pr on pr.id = g.programme_id
    join subject sub on sub.programme_id = pr.id
    join period p on p.campus_id = pr.campus_id and not p.is_break
   order by s.id, sub.code, p.ordinal limit 1;
grant select on fx to schoomano_app;

set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.log(p_d date, p_per uuid, p_plan uuid default null) returns uuid language sql as $$
  insert into lesson_log (tenant_id, class_section_id, subject_id, taught_on, period_id, lesson_plan_id, summary, recorded_by)
  select '10000000-0000-4000-8000-000000000001', sec, subj, p_d, p_per, p_plan, 'Introduced fractions', '13000000-0000-4000-8000-000000000002' from fx
  returning id $$;

-- LL1: dates are today or the last 30 days; the period must be a lesson period of the class's campus; one entry per slot.
do $$ declare per uuid; brk uuid; oth uuid; begin
  select fx.per, fx.brk, fx.other_campus_period into per, brk, oth from fx;
  perform pg_temp.log(current_date, per);
  begin perform pg_temp.log(current_date, per); raise exception 'LL1 failed: same slot twice';
  exception when unique_violation then null; end;
  begin perform pg_temp.log(current_date + 1, null); raise exception 'LL1 failed: future date';
  exception when check_violation then null; end;
  begin perform pg_temp.log(current_date - 31, null); raise exception 'LL1 failed: too old';
  exception when check_violation then null; end;
  if brk is not null then
    begin perform pg_temp.log(current_date - 1, brk); raise exception 'LL1 failed: break period';
    exception when check_violation then null; end;
  end if;
  if oth is not null then
    begin perform pg_temp.log(current_date - 1, oth); raise exception 'LL1 failed: another campus period';
    exception when check_violation then null; end;
  end if;
  raise notice 'LL1 pass: dates, periods and one entry per slot';
end $$;

-- LL2: a plan for another subject is refused; wording can be corrected, the slot never moves, nothing is deleted.
do $$ declare lid uuid; begin
  lid := pg_temp.log(current_date - 2, null);
  update lesson_log set summary = 'Introduced fractions and halves' where lesson_log.id = lid;
  begin update lesson_log set taught_on = current_date - 3 where lesson_log.id = lid; raise exception 'LL2 failed: date moved';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from lesson_log where lesson_log.id = lid; raise exception 'LL2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'LL2 pass: corrected in place, never moved or deleted';
end $$;

-- LL3: a plan must be for the class's grade and subject.
do $$ declare other uuid; mine uuid; good uuid; begin
  reset role;
  insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
    select '10000000-0000-4000-8000-000000000001', s.grade_level_id, o.id, 1, 'Other subject unit', '13000000-0000-4000-8000-000000000001'
      from fx join class_section s on s.id = fx.sec join subject cur on cur.id = fx.subj
      join subject o on o.programme_id = cur.programme_id and o.id <> cur.id limit 1 returning id into other;
  insert into curriculum_unit (tenant_id, grade_level_id, subject_id, ordinal, title, created_by)
    select '10000000-0000-4000-8000-000000000001', s.grade_level_id, fx.subj, 1, 'Same subject unit', '13000000-0000-4000-8000-000000000001'
      from fx join class_section s on s.id = fx.sec returning id into mine;
  insert into lesson_plan (tenant_id, unit_id, title, objectives, author_id)
    values ('10000000-0000-4000-8000-000000000001', other, 'Other subject plan', 'Something else', '13000000-0000-4000-8000-000000000002') returning id into good;
  set local role schoomano_app;
  begin perform pg_temp.log(current_date - 4, null, good); raise exception 'LL3 failed: plan of another subject accepted';
  exception when check_violation then null; end;
  reset role;
  insert into lesson_plan (tenant_id, unit_id, title, objectives, author_id)
    values ('10000000-0000-4000-8000-000000000001', mine, 'Right plan', 'Fractions', '13000000-0000-4000-8000-000000000002') returning id into good;
  set local role schoomano_app;
  perform pg_temp.log(current_date - 4, null, good);
  raise notice 'LL3 pass: plan must match grade and subject';
end $$;

rollback;
