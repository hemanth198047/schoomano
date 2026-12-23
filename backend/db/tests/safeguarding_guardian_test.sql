-- B175 decisions about telling guardians, and the wider list of concern kinds. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.report(cat text default 'OTHER') returns uuid language sql as $$
  insert into safeguarding_report (tenant_id, student_person_id, category, severity, description, reported_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', cat, 'HIGH', 'A concern worth recording here', '13000000-0000-4000-8000-000000000002')
  returning id $$;
create function pg_temp.decide(r uuid, d text, why text, review date) returns uuid language sql as $$
  insert into safeguarding_guardian_decision (tenant_id, report_id, decision, reason, review_on, decided_by)
  values ('10000000-0000-4000-8000-000000000001', r, d, why, review, '13000000-0000-4000-8000-000000000001') returning id $$;

-- GD1: the newer kinds of concern are accepted; an unknown kind is not.
do $$ declare r uuid; begin
  perform pg_temp.report('SELF_HARM_RISK'); perform pg_temp.report('SUBSTANCE'); perform pg_temp.report('MISSING_CHILD'); perform pg_temp.report('HOME_CONCERN');
  begin perform pg_temp.report('GOSSIP'); raise exception 'GD1 failed: unknown kind';
  exception when check_violation then null; end;
  raise notice 'GD1 pass: kinds of concern';
end $$;

-- GD2: telling needs nothing more; holding back needs a real reason and a date within 90 days to look again.
do $$ declare r uuid := pg_temp.report(); begin
  perform pg_temp.decide(r, 'INFORMED', null, null);
  begin perform pg_temp.decide(r, 'WITHHELD', null, current_date + 10); raise exception 'GD2 failed: withheld without a reason';
  exception when check_violation then null; end;
  begin perform pg_temp.decide(r, 'WITHHELD', 'Short', current_date + 10); raise exception 'GD2 failed: reason too short';
  exception when check_violation then null; end;
  begin perform pg_temp.decide(r, 'WITHHELD', 'The parent may be the person of concern', null); raise exception 'GD2 failed: withheld without a date';
  exception when check_violation then null; end;
  begin perform pg_temp.decide(r, 'WITHHELD', 'The parent may be the person of concern', current_date + 200); raise exception 'GD2 failed: date too far';
  exception when check_violation then null; end;
  begin perform pg_temp.decide(r, 'WITHHELD', 'The parent may be the person of concern', current_date); raise exception 'GD2 failed: date today';
  exception when check_violation then null; end;
  begin perform pg_temp.decide(r, 'INFORMED', null, current_date + 3); raise exception 'GD2 failed: informed with a review date';
  exception when check_violation then null; end;
  perform pg_temp.decide(r, 'WITHHELD', 'The parent may be the person of concern', current_date + 14);
  raise notice 'GD2 pass: holding back needs a reason and a date';
end $$;

-- GD3: decisions are never changed or removed, and a closed report takes none.
do $$ declare r uuid := pg_temp.report(); d uuid; begin
  d := pg_temp.decide(r, 'INFORMED', null, null);
  begin update safeguarding_guardian_decision set decision = 'WITHHELD' where id = d; raise exception 'GD3 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from safeguarding_guardian_decision where id = d; raise exception 'GD3 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  update safeguarding_report set status = 'TRIAGED' where id = r;
  update safeguarding_report set status = 'CLOSED' where id = r;
  begin perform pg_temp.decide(r, 'INFORMED', null, null); raise exception 'GD3 failed: decision on a closed report';
  exception when check_violation then null; end;
  raise notice 'GD3 pass: decisions are permanent';
end $$;
rollback;
