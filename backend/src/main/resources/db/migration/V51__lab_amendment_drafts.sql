ALTER TABLE lab_drafts ADD COLUMN amends_id uuid REFERENCES lab_results(id), ADD COLUMN amendment_reason text;
ALTER TABLE lab_drafts ADD CONSTRAINT lab_draft_amendment_reason CHECK(amends_id IS NULL OR (amendment_reason IS NOT NULL AND length(trim(amendment_reason))>0));
