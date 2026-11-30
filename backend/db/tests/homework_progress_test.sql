-- B86 homework progress. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

create function pg_temp.hw() returns uuid language sql as $$
  insert into homework (tenant_id, class_section_id, subject_id, title, due_on, created_by)
  values ('10000000-0000-4000-8000-000000000001', md5('section-CBSE-K12-5-A')::uuid,
          (select s.id from subject s join programme p on p.id = s.programme_id where p.code = 'CBSE-K12' and s.code = 'SCI'),
          'Progress homework', current_date + 2, '13000000-0000-4000-8000-000000000001') returning id $$;
create function pg_temp.sub(h uuid, st uuid, status text default 'SUBMITTED') returns void language sql as $$
  insert into homework_submission (tenant_id, homework_id, student_person_id, status, marked_by)
  values ('10000000-0000-4000-8000-000000000001', h, st, status, '13000000-0000-4000-8000-000000000001') $$;

-- HP1: only a child of the class, once per homework; the status can change but not the child.
do $$ declare h uuid := pg_temp.hw(); anaya uuid := '13000000-0000-4000-8000-000000000020'; begin
  perform pg_temp.sub(h, anaya);
  begin perform pg_temp.sub(h, anaya); raise exception 'HP1 failed: second row for the same child';
  exception when unique_violation then null; end;
  begin perform pg_temp.sub(h, '13000000-0000-4000-8000-000000000001'); raise exception 'HP1 failed: a non-pupil accepted';
  exception when check_violation then null; end;
  update homework_submission set status = 'LATE', feedback = 'Next time by Friday' where homework_id = h;
  begin update homework_submission set student_person_id = '13000000-0000-4000-8000-000000000001' where homework_id = h;
    raise exception 'HP1 failed: child changed';
  exception when check_violation or insufficient_privilege then null; end;
  begin delete from homework_submission; raise exception 'HP1 failed: row deleted';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'HP1 pass: one row per child of the class, status can change';
end $$;

-- HP2: nothing is added once the homework is cancelled.
do $$ declare h uuid := pg_temp.hw(); anaya uuid := '13000000-0000-4000-8000-000000000020'; begin
  update homework set status = 'CANCELLED' where id = h;
  begin perform pg_temp.sub(h, anaya); raise exception 'HP2 failed: submission on cancelled homework';
  exception when check_violation then null; end;
  begin insert into homework_acknowledgement (tenant_id, homework_id, student_person_id, acknowledged_by)
      values ('10000000-0000-4000-8000-000000000001', h, anaya, '13000000-0000-4000-8000-000000000001');
    raise exception 'HP2 failed: acknowledgement on cancelled homework';
  exception when check_violation then null; end;
  raise notice 'HP2 pass: cancelled homework takes no progress';
end $$;

-- HP3: an acknowledgement is kept once and never changed.
do $$ declare h uuid := pg_temp.hw(); anaya uuid := '13000000-0000-4000-8000-000000000020'; begin
  insert into homework_acknowledgement (tenant_id, homework_id, student_person_id, acknowledged_by)
    values ('10000000-0000-4000-8000-000000000001', h, anaya, '13000000-0000-4000-8000-000000000001');
  begin insert into homework_acknowledgement (tenant_id, homework_id, student_person_id, acknowledged_by)
      values ('10000000-0000-4000-8000-000000000001', h, anaya, '13000000-0000-4000-8000-000000000001');
    raise exception 'HP3 failed: acknowledged twice';
  exception when unique_violation then null; end;
  begin update homework_acknowledgement set acknowledged_at = now() - interval '1 day'; raise exception 'HP3 failed: edited';
  exception when check_violation or insufficient_privilege then null; end;
  raise notice 'HP3 pass: acknowledgements are kept once';
end $$;

rollback;
