-- B110 notice templates. Run as the schema owner after migrations + dev seeds; rolls back.
\set ON_ERROR_STOP on
set client_min_messages = notice;
begin;
set local role schoomano_app;
select set_config('app.tenant_id', '10000000-0000-4000-8000-000000000001', true);

-- NT1: a campus keeps one template per title (any letter case), with real wording; they can be removed but not rewritten in place.
do $$ declare t uuid; begin
  insert into notice_template (tenant_id, campus_id, title, body, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Holiday notice', 'School is closed on {date}.',
     '13000000-0000-4000-8000-000000000001') returning id into t;
  begin insert into notice_template (tenant_id, campus_id, title, body, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', ' HOLIDAY notice ', 'Again', '13000000-0000-4000-8000-000000000001');
    raise exception 'NT1 failed: duplicate title';
  exception when unique_violation then null; end;
  insert into notice_template (tenant_id, campus_id, title, body, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000002', 'Holiday notice', 'Other campus', '13000000-0000-4000-8000-000000000001');
  begin insert into notice_template (tenant_id, campus_id, title, body, created_by) values
    ('10000000-0000-4000-8000-000000000001', '12000000-0000-4000-8000-000000000001', 'Empty', '   ', '13000000-0000-4000-8000-000000000001');
    raise exception 'NT1 failed: blank body';
  exception when check_violation then null; end;
  begin update notice_template set body = 'changed' where id = t;
    raise exception 'NT1 failed: edited in place';
  exception when insufficient_privilege then null; end;
  delete from notice_template where id = t;
  raise notice 'NT1 pass: one template per title per campus';
end $$;
rollback;
