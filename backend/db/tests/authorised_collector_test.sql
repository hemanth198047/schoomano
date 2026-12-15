-- B130 authorised collectors. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
create function pg_temp.col(nm text, stu uuid default '13000000-0000-4000-8000-000000000020') returns uuid language sql as $$
  insert into authorised_collector (tenant_id, student_person_id, name, relation, added_by)
  values ('10000000-0000-4000-8000-000000000001', stu, nm, 'Uncle', '13000000-0000-4000-8000-000000000002') returning id $$;
grant execute on function pg_temp.col(text, uuid) to schoomano_app;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- AC1: only for enrolled children; one active entry per name; at most 6 active.
do $$ begin
  begin perform pg_temp.col('Ravi Kumar', '13000000-0000-4000-8000-000000000002'); raise exception 'AC1 failed: non-student';
  exception when check_violation then null; end;
  perform pg_temp.col('Ravi Kumar');
  begin perform pg_temp.col('ravi kumar'); raise exception 'AC1 failed: duplicate name';
  exception when unique_violation then null; end;
  perform pg_temp.col('Collector Two'); perform pg_temp.col('Collector Three'); perform pg_temp.col('Collector Four');
  perform pg_temp.col('Collector Five'); perform pg_temp.col('Collector Six');
  begin perform pg_temp.col('Collector Seven'); raise exception 'AC1 failed: seventh collector';
  exception when check_violation then null; end;
  raise notice 'AC1 pass';
end $$;

-- AC2: an entry is only retired, once, never edited or deleted; a retired name can be added again.
do $$ declare p uuid; begin
  select id into p from authorised_collector where name = 'Ravi Kumar';
  begin update authorised_collector set name = 'Someone Else' where id = p; raise exception 'AC2 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  begin update authorised_collector set status = 'RETIRED' where id = p; raise exception 'AC2 failed: retired without who';
  exception when check_violation then null; end;
  update authorised_collector set status = 'RETIRED', retired_by = '13000000-0000-4000-8000-000000000002', retired_at = now() where id = p;
  begin update authorised_collector set status = 'ACTIVE', retired_by = null, retired_at = null where id = p; raise exception 'AC2 failed: revived';
  exception when check_violation then null; end;
  perform pg_temp.col('Ravi Kumar');
  raise notice 'AC2 pass';
end $$;

-- AC3: isolation between schools.
do $$ begin
  perform set_config('app.tenant_id', '20000000-0000-4000-8000-000000000001', true);
  if exists (select 1 from authorised_collector) then raise exception 'AC3 failed: other school sees collectors'; end if;
  raise notice 'AC3 pass';
end $$;
rollback;
\echo authorised_collector_test OK
