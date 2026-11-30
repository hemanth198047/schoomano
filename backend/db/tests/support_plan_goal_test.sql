-- B90 support plan goals. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.kase() returns uuid language sql as $$
  insert into student_support_case (tenant_id, student_person_id, category, title, opened_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'LEARNING', 'Reading support', '13000000-0000-4000-8000-000000000001')
  returning id $$;
create function pg_temp.goal(k uuid, target date default null) returns uuid language sql as $$
  insert into support_plan_goal (tenant_id, case_id, goal, target_on, created_by)
  values ('10000000-0000-4000-8000-000000000001', k, 'Read a short paragraph aloud unaided', target, '13000000-0000-4000-8000-000000000001')
  returning id $$;

-- SG1: goals start open, are never edited, and the target date is sensible; at most 10 open at once.
do $$ declare k uuid := pg_temp.kase(); g uuid; begin
  g := pg_temp.goal(k, current_date + 30);
  begin perform pg_temp.goal(k, current_date - 3); raise exception 'SG1 failed: past target accepted';
  exception when check_violation then null; end;
  begin update support_plan_goal set goal = 'A different aim altogether' where id = g; raise exception 'SG1 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from support_plan_goal where id = g; raise exception 'SG1 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  for i in 2..10 loop perform pg_temp.goal(k); end loop;
  begin perform pg_temp.goal(k); raise exception 'SG1 failed: an 11th open goal accepted';
  exception when check_violation then null; end;
  raise notice 'SG1 pass: goals are kept as written and limited';
end $$;

-- SG2: a goal ends once (dropping needs a reason), and a closed case freezes its goals.
do $$ declare k uuid := pg_temp.kase(); g uuid; h uuid; begin
  g := pg_temp.goal(k); h := pg_temp.goal(k);
  begin update support_plan_goal set status = 'DROPPED', concluded_at = now(), concluded_by = '13000000-0000-4000-8000-000000000001' where id = g;
    raise exception 'SG2 failed: dropped with no reason';
  exception when check_violation then null; end;
  update support_plan_goal set status = 'MET', outcome_note = 'Did it at assembly', concluded_at = now(), concluded_by = '13000000-0000-4000-8000-000000000001' where id = g;
  begin update support_plan_goal set status = 'DROPPED', outcome_note = 'Changed our minds', concluded_at = now(), concluded_by = '13000000-0000-4000-8000-000000000001' where id = g;
    raise exception 'SG2 failed: ended twice';
  exception when check_violation then null; end;
  update student_support_case set status = 'CLOSED', closed_reason = 'Settled well', closed_at = now() where id = k;
  begin update support_plan_goal set status = 'MET', concluded_at = now(), concluded_by = '13000000-0000-4000-8000-000000000001' where id = h;
    raise exception 'SG2 failed: goal ended on a closed case';
  exception when check_violation then null; end;
  begin perform pg_temp.goal(k); raise exception 'SG2 failed: goal added to a closed case';
  exception when check_violation then null; end;
  raise notice 'SG2 pass: goals end once and freeze with the case';
end $$;

rollback;
