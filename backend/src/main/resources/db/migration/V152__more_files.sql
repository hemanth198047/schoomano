-- B204 / M11, M16: files on safeguarding reports and staff leave requests. Read only by those who may already read the record.
alter table attachment drop constraint attachment_kind_check;
alter table attachment add constraint attachment_kind_check
  check (kind in ('HOMEWORK','PURCHASE_REQUEST','STAFF_CONTRACT','ADMISSION','NOTICE','NOTICE_SCHEDULED','WORKFLOW_REQUEST','SAFEGUARDING_REPORT','LEAVE_REQUEST'));
