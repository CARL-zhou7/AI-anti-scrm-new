ALTER TABLE im_transcript ADD COLUMN requested_in_chat BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE im_transcript t SET t.requested_in_chat=TRUE
WHERE EXISTS (SELECT 1 FROM im_request_receipt r WHERE r.operation='IM_TRANSCRIBE'
    AND r.scope_id=t.message_id AND r.resource_id=t.id);
