"""Configuration and trusted, mounted metadata mappings. No import-time network access."""

from dataclasses import dataclass
from pathlib import Path
import json
import re
import uuid


class AttachmentError(Exception):
    def __init__(self, code, *, blocked=False):
        self.code = code
        self.blocked = blocked
        super().__init__(f"Attachment processing failed ({code})")


def require(value, code="INVALID_CONFIG", *, blocked=True):
    if not value:
        raise AttachmentError(code, blocked=blocked)


def canonical_uuid(value):
    try:
        require(isinstance(value, str) and str(uuid.UUID(value)) == value, "INVALID_REFERENCE")
        return value
    except (ValueError, TypeError, AttributeError):
        raise AttachmentError("INVALID_REFERENCE", blocked=True) from None


def identifier(value):
    require(isinstance(value, str) and re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]{0,62}", value), "INVALID_MAPPING")
    return value


def document(path):
    def pairs(items):
        result = {}
        for k, v in items:
            require(k not in result, "INVALID_MAPPING")
            result[k] = v
        return result

    try:
        p = Path(path)
        require(p.stat().st_size <= 1024 * 1024, "INVALID_MAPPING")
        return json.loads(p.read_text(), object_pairs_hook=pairs)
    except AttachmentError:
        raise
    except Exception:
        raise AttachmentError("INVALID_MAPPING", blocked=True) from None


@dataclass(frozen=True)
class Config:
    dsn: str
    schema: str
    table: str
    instance: str
    provider: str
    auth: dict
    hosts: tuple[str, ...]
    private_network: bool = False
    max_files: int = 100
    max_bytes: int = 1024 * 1024 * 1024
    timeout: int = 30
    attempts: int = 3
    # Mapping registry supplied in the source configuration; RecordResolver validates its shape.
    mappings: dict | None = None

    @classmethod
    def parse(cls, value):
        require(isinstance(value, dict))
        allowed = {
            "database",
            "source_instance_id",
            "source_type",
            "authentication",
            "allowed_hosts",
            "allow_private_network",
            "max_files_per_sync",
            "max_file_bytes",
            "timeout_seconds",
            "retry_attempts",
            "mappings",
        }
        require(not set(value) - allowed)
        mappings = value.get("mappings")
        require(isinstance(value.get("mappings", {}), dict))
        db = value.get("database", {})
        require(isinstance(db, dict) and not set(db) - {"dsn", "schema", "table"})
        require(isinstance(db.get("dsn"), str) and db["dsn"])
        provider = value.get("source_type")
        require(provider in {"google_drive", "jira", "confluence", "slack", "http"})
        instance = value.get("source_instance_id")
        require(isinstance(instance, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,127}", instance))
        auth = value.get("authentication", {})
        require(isinstance(auth, dict) and auth.get("type") in {"none", "bearer", "basic", "google_service_account"})
        typ = auth["type"]
        require(
            set(auth)
            == {"type"}
            | {"none": set(), "bearer": {"token"}, "basic": {"username", "password"}, "google_service_account": {"service_account_info"}}[
                typ
            ]
        )
        require(
            all(
                isinstance(v, str) and v and "\r" not in v and "\n" not in v
                for k, v in auth.items()
                if k not in {"type", "service_account_info"}
            )
        )
        require((provider == "google_drive") == (typ == "google_service_account"))
        if typ == "google_service_account":
            require(isinstance(auth.get("service_account_info"), str))
            try:
                a = json.loads(auth["service_account_info"])
                require(a.get("type") == "service_account" and a.get("token_uri") == "https://oauth2.googleapis.com/token")
            except (ValueError, AttributeError):
                raise AttachmentError("INVALID_CONFIG", blocked=True) from None
        hosts = value.get("allowed_hosts", ["www.googleapis.com"] if provider == "google_drive" else [])
        require(
            isinstance(hosts, list)
            and 0 < len(hosts) <= 32
            and all(isinstance(h, str) and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9.-]{0,252}", h) for h in hosts)
        )
        if provider == "google_drive":
            require(hosts == ["www.googleapis.com"])
        private = value.get("allow_private_network", False)
        require(type(private) is bool)
        ints = [
            ("max_files_per_sync", 100, 1, 10000),
            ("max_file_bytes", 1024**3, 1, 1024**3),
            ("timeout_seconds", 30, 1, 120),
            ("retry_attempts", 3, 1, 5),
        ]
        bounds = []
        for k, default, lo, hi in ints:
            v = value.get(k, default)
            require(type(v) is int and lo <= v <= hi)
            bounds.append(v)
        return cls(
            db["dsn"],
            identifier(db.get("schema", "app")),
            identifier(db.get("table", "attachments")),
            instance,
            provider,
            auth,
            tuple(h.lower() for h in hosts),
            private,
            *bounds,
            mappings,
        )
