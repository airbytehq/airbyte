-- Apply to an app-managed database. Airbyte sync does not create or migrate this table.
CREATE SCHEMA IF NOT EXISTS app;
CREATE TABLE IF NOT EXISTS app.attachments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    source_instance_id text NOT NULL,
    source_type text NOT NULL,
    source_file_key text NOT NULL,
    parent_refs jsonb NOT NULL DEFAULT '[]',
    source_ref jsonb NOT NULL,
    requested boolean NOT NULL DEFAULT false,
    status text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','processing','uploaded','failed','blocked')),
    processing_token uuid,
    attempt_count integer NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_retry_at timestamptz,
    s3_uri text,
    uploaded_at timestamptz,
    last_error_code text,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE (source_instance_id, source_file_key),
    CHECK (jsonb_typeof(parent_refs)='array' AND jsonb_typeof(source_ref)='object'),
    CHECK (status NOT IN ('processing','uploaded') OR processing_token IS NOT NULL),
    CHECK (status <> 'uploaded' OR (s3_uri IS NOT NULL AND uploaded_at IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS attachments_requested_idx
  ON app.attachments (source_instance_id,status,next_retry_at) WHERE requested=true;
