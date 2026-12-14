"""Atomic claims and explicit recovery; only the application's completion endpoint marks uploaded."""

from dataclasses import dataclass
from datetime import datetime

import psycopg
from psycopg import sql
from psycopg.rows import dict_row

from .config import canonical_uuid, require


@dataclass(frozen=True)
class Work:
    id: str
    token: str
    file_key: str
    source_ref: dict


@dataclass(frozen=True)
class PendingFile:
    id: str
    created_at: datetime
    source_ref: dict


def validate_preview_limit(limit):
    require(type(limit) is int, "INVALID_CONFIG")
    require(limit > 0, "INVALID_CONFIG")


class PostgresQueue:
    def __init__(self, config):
        self.config = config
        self.table = sql.Identifier(config.schema, config.table)
        self.conn = psycopg.connect(config.dsn, connect_timeout=10, autocommit=True, row_factory=dict_row)
        self.conn.execute("SET statement_timeout = '15s'")
        self.locked = False

    def check(self):
        self.conn.execute(
            sql.SQL(
                "SELECT id,source_instance_id,source_type,source_file_key,source_ref,requested,status,processing_token,attempt_count,next_retry_at,updated_at FROM {} LIMIT 0"
            ).format(self.table)
        )

    def begin(self):
        self.check()
        self.locked = self.conn.execute(
            "SELECT pg_try_advisory_lock(hashtextextended(%s, 0)) AS locked",
            ("source-attachment:" + self.config.instance,),
        ).fetchone()["locked"]
        require(self.locked, "SOURCE_BUSY", blocked=False)
        # A new job must not silently abandon a processing row or replace its token.
        pending = self.conn.execute(
            sql.SQL(
                "SELECT 1 FROM {} WHERE source_instance_id=%s AND source_type=%s AND status='processing' LIMIT 1"
            ).format(self.table),
            (self.config.instance, self.config.provider),
        ).fetchone()
        require(pending is None, "RECOVERY_REQUIRED")
        self.cutoff = self.conn.execute("SELECT clock_timestamp() AS t").fetchone()["t"]

    # One predicate for peek() and claim(), so a preview always matches what claim() takes next.
    DUE = """source_instance_id=%s AND source_type=%s AND requested=true
            AND status IN ('pending','failed') AND updated_at<=%s
            AND (next_retry_at IS NULL OR next_retry_at<=%s)"""

    def peek(self, limit):
        """Preview the references of the next files claim() would take; read-only, claims nothing."""
        return [row.source_ref for row in self.preview(limit)]

    def preview(self, limit):
        """Give CDK a bounded file list without claiming or decrypting any file."""
        validate_preview_limit(limit)
        query = sql.SQL(
            "SELECT id,created_at,source_ref FROM {table} WHERE " + self.DUE + " ORDER BY created_at,id LIMIT %s"
        ).format(table=self.table)
        rows = self.conn.execute(
            query, (self.config.instance, self.config.provider, self.cutoff, self.cutoff, limit)
        ).fetchall()
        return [PendingFile(canonical_uuid(str(row["id"])), row["created_at"], row["source_ref"]) for row in rows]

    def claim(self, attachment_id=None):
        identity_filter = ""
        arguments = [self.config.instance, self.config.provider, self.cutoff, self.cutoff]
        if attachment_id is not None:
            identity_filter = " AND id=%s"
            arguments.append(canonical_uuid(attachment_id))
        query = sql.SQL(
            """
        WITH chosen AS (
          SELECT id FROM {table}
          WHERE """
            + self.DUE
            + identity_filter
            + """
          ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1
        )
        UPDATE {table} a SET status='processing',processing_token=gen_random_uuid(),
          attempt_count=a.attempt_count+1,last_error_code=NULL,updated_at=clock_timestamp()
        FROM chosen WHERE a.id=chosen.id
        RETURNING a.id,a.processing_token,a.source_file_key,a.source_ref
        """
        ).format(table=self.table)
        r = self.conn.execute(query, arguments).fetchone()
        if r is None:
            return None
        return Work(
            canonical_uuid(str(r["id"])),
            canonical_uuid(str(r["processing_token"])),
            r["source_file_key"],
            r["source_ref"],
        )

    def fail(self, work, error):
        result = self.conn.execute(
            sql.SQL("""UPDATE {} SET status=%s,last_error_code=%s,
          next_retry_at=CASE WHEN %s THEN NULL ELSE clock_timestamp()+interval '60 seconds' END,
          updated_at=clock_timestamp() WHERE id=%s AND source_instance_id=%s AND status='processing' AND processing_token=%s
          """).format(self.table),
            (
                "blocked" if error.blocked else "failed",
                error.code,
                error.blocked,
                work.id,
                self.config.instance,
                work.token,
            ),
        )
        require(result.rowcount == 1, "STALE_PROCESSING_TOKEN")

    def close(self):
        self.conn.close()  # Session advisory lock is released even on errors.
