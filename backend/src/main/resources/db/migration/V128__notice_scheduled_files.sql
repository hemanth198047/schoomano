-- B170: files can wait with a scheduled notice and go out with it. When the notice is released the files are copied to the sent notice.
alter table attachment drop constraint attachment_kind_check;
alter table attachment add constraint attachment_kind_check
  check (kind in ('HOMEWORK','PURCHASE_REQUEST','STAFF_CONTRACT','ADMISSION','NOTICE','NOTICE_SCHEDULED'));

create or replace function notice_release_due(p_limit integer) returns integer
language plpgsql security definer set search_path = public as $$
declare s notice_scheduled%rowtype; nid uuid; done integer := 0;
begin
  for s in select * from notice_scheduled where status = 'SCHEDULED' and send_at <= now()
            order by send_at limit p_limit for update skip locked
  loop
    begin
      perform set_config('app.tenant_id', s.tenant_id::text, true);
      insert into notice (tenant_id, campus_id, class_section_id, programme_id, family_student_id, kind, title, body, sms_text, created_by)
      values (s.tenant_id, s.campus_id, s.class_section_id, s.programme_id, s.family_student_id, 'ANNOUNCEMENT', s.title, s.body, s.sms_text, s.created_by)
      returning id into nid;
      insert into attachment (tenant_id, kind, owner_id, file_name, content_type, size_bytes, sha256, content, uploaded_by, uploaded_at)
      select a.tenant_id, 'NOTICE', nid, a.file_name, a.content_type, a.size_bytes, a.sha256, a.content, a.uploaded_by, a.uploaded_at
        from attachment a where a.tenant_id = s.tenant_id and a.kind = 'NOTICE_SCHEDULED' and a.owner_id = s.id;
      perform notice_publish(nid);
      update notice_scheduled set status = 'SENT', notice_id = nid where id = s.id;
      done := done + 1;
    exception when others then
      update notice_scheduled
         set attempts = attempts + 1, last_error = left(sqlerrm, 300),
             status = case when attempts + 1 >= 3 then 'FAILED' else 'SCHEDULED' end
       where id = s.id;
    end;
  end loop;
  perform set_config('app.tenant_id', '', true);
  return done;
end $$;
