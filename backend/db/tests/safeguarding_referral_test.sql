-- B88 safeguarding referrals. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.report() returns uuid language sql as $$
  insert into safeguarding_report (tenant_id, student_person_id, category, severity, description, reported_by)
  values ('10000000-0000-4000-8000-000000000001', '13000000-0000-4000-8000-000000000020', 'OTHER', 'LOW', 'A concern worth recording here', '13000000-0000-4000-8000-000000000002')
  returning id $$;
create function pg_temp.refer(r uuid, d date) returns void language sql as $$
  insert into safeguarding_referral (tenant_id, report_id, agency, referred_on, recorded_by)
  values ('10000000-0000-4000-8000-000000000001', r, 'CHILDLINE', d, '13000000-0000-4000-8000-000000000001') $$;

-- SR1: a referral is dated between the report and today.
do $$ declare r uuid := pg_temp.report(); begin
  perform pg_temp.refer(r, current_date);
  begin perform pg_temp.refer(r, current_date + 5); raise exception 'SR1 failed: future date accepted';
  exception when check_violation then null; end;
  begin perform pg_temp.refer(r, current_date - 10); raise exception 'SR1 failed: date before the report accepted';
  exception when check_violation then null; end;
  raise notice 'SR1 pass: referral dates are sane';
end $$;

-- SR2: referrals are permanent, and a closed report takes none.
do $$ declare r uuid := pg_temp.report(); begin
  perform pg_temp.refer(r, current_date);
  begin update safeguarding_referral set agency = 'POLICE'; raise exception 'SR2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from safeguarding_referral; raise exception 'SR2 failed: deleted';
  exception when check_violation or insufficient_privilege then null; end;
  update safeguarding_report set status = 'TRIAGED' where id = r;
  update safeguarding_report set status = 'CLOSED' where id = r;
  begin perform pg_temp.refer(r, current_date); raise exception 'SR2 failed: referral on a closed report';
  exception when check_violation then null; end;
  raise notice 'SR2 pass: referrals are permanent and stop when the report closes';
end $$;

rollback;
