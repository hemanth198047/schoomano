-- B202 / M26: supporting documents can be attached to an approval request (the requester adds them while it is open).
alter table attachment drop constraint attachment_kind_check;
alter table attachment add constraint attachment_kind_check
  check (kind in ('HOMEWORK','PURCHASE_REQUEST','STAFF_CONTRACT','ADMISSION','NOTICE','NOTICE_SCHEDULED','WORKFLOW_REQUEST'));
