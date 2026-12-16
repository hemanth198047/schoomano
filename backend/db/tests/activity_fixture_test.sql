-- B144 fixtures. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);
create temp table ids (k text primary key, v uuid);
grant all on ids to schoomano_app;
do $$ declare a uuid; begin
  insert into activity (tenant_id, campus_id, academic_year_id, name, kind)
    values ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', '15000000-0000-4000-8000-000000000001', 'Fixture test football', 'SPORT') returning id into a;
  insert into ids values ('a', a);
end $$;
set local role schoomano_app;

-- FX1: a fixture starts scheduled; a result needs both scores; a cancellation needs a reason; it cannot be played before its day.
do $$ declare a uuid; f uuid; g uuid; t uuid := '10000000-0000-4000-8000-000000000001'; me uuid := '13000000-0000-4000-8000-000000000002';
begin
  select v into a from ids where k='a';
  begin insert into activity_fixture (tenant_id, activity_id, fixture_on, opponent, home_away, status, our_score, their_score, created_by, closed_by, closed_at)
    values (t, a, current_date - 1, 'Hill School', 'HOME', 'PLAYED', 1, 0, me, me, now()); raise exception 'FX1 failed: starts played';
  exception when check_violation then null; end;
  insert into activity_fixture (tenant_id, activity_id, fixture_on, opponent, home_away, created_by) values (t, a, current_date - 1, 'Hill School', 'HOME', me) returning id into f;
  insert into activity_fixture (tenant_id, activity_id, fixture_on, opponent, home_away, created_by) values (t, a, current_date + 5, 'Lake School', 'AWAY', me) returning id into g;
  begin update activity_fixture set status = 'PLAYED', our_score = 2, closed_by = me, closed_at = now() where id = f; raise exception 'FX1 failed: one score';
  exception when check_violation then null; end;
  begin update activity_fixture set status = 'CANCELLED', closed_by = me, closed_at = now() where id = f; raise exception 'FX1 failed: no reason';
  exception when check_violation then null; end;
  begin update activity_fixture set status = 'PLAYED', our_score = 2, their_score = 1, closed_by = me, closed_at = now() where id = g; raise exception 'FX1 failed: before its day';
  exception when check_violation then null; end;
  update activity_fixture set status = 'PLAYED', our_score = 2, their_score = 1, closed_by = me, closed_at = now() where id = f;
  insert into ids values ('f', f), ('g', g);
  raise notice 'FX1 pass';
end $$;

-- FX2: a played fixture stays closed; details cannot change; nothing is deleted.
do $$ declare f uuid; g uuid; me uuid := '13000000-0000-4000-8000-000000000002';
begin
  select v into f from ids where k='f'; select v into g from ids where k='g';
  begin update activity_fixture set status = 'CANCELLED', our_score = null, their_score = null, cancel_reason = 'Changed my mind', closed_by = me, closed_at = now() where id = f;
    raise exception 'FX2 failed: reopened'; exception when check_violation then null; end;
  begin update activity_fixture set opponent = 'Other School' where id = g; raise exception 'FX2 failed: details'; exception when check_violation or insufficient_privilege then null; end;
  begin delete from activity_fixture where id = g; raise exception 'FX2 failed: deleted'; exception when check_violation or insufficient_privilege then null; end;
  reset role;
  begin update activity_fixture set opponent = 'Other School' where id = g; raise exception 'FX2 failed: details by owner'; exception when check_violation then null; end;
  begin delete from activity_fixture where id = g; raise exception 'FX2 failed: deleted by owner'; exception when check_violation then null; end;
  raise notice 'FX2 pass';
end $$;
rollback;
\echo activity_fixture_test OK
