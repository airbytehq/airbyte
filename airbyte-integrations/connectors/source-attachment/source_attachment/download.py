"""Bounded downloads with pinned DNS, verified TLS and no credential forwarding across origins."""

import base64
import hashlib
import http.client
import ipaddress
import json
import os
import re
import shutil
import socket
import ssl
import tempfile
import time
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import parse_qs, parse_qsl, quote, urlencode, urljoin, urlsplit, urlunsplit

from airbyte_cdk.models import FailureType

from .config import AttachmentError, require
from .download_errors import classify_download_error
from .errors import AttachmentDownloadError, AttachmentFatalError, AttachmentMetadataError

DOWNLOAD_BUDGET_SECONDS = 600
STAGING_RESERVE_BYTES = 1024 * 1024
DOWNLOAD_CHUNK_BYTES = 64 * 1024


@dataclass(frozen=True)
class Attachment:
    file_id: str
    version: str
    url: str
    size: int
    md5: str | None = None

    def key(self, provider):
        return f"{provider}:{self.file_id}:{self.version}"


class Authentication:
    def __init__(self, config):
        self.config = config
        self.credentials = None
        if config.auth["type"] == "google_service_account":
            from google.oauth2 import service_account

            try:
                self.credentials = service_account.Credentials.from_service_account_info(
                    json.loads(config.auth["service_account_info"]),
                    scopes=["https://www.googleapis.com/auth/drive.readonly"],
                )
            except Exception:
                raise AttachmentError("INVALID_CREDENTIALS", blocked=True) from None

    def headers(self):
        typ = self.config.auth["type"]
        if typ == "bearer":
            return {"Authorization": "Bearer " + self.config.auth["token"]}
        if typ == "basic":
            a = self.config.auth
            return {
                "Authorization": "Basic " + base64.b64encode((a["username"] + ":" + a["password"]).encode()).decode()
            }
        if self.credentials is not None:
            from google.auth.transport.requests import Request

            try:
                if not self.credentials.valid:
                    self.credentials.refresh(Request())
                return {"Authorization": "Bearer " + self.credentials.token}
            except Exception:
                raise AttachmentError("AUTHENTICATION_FAILED", blocked=True) from None
        return {}


def origin(url):
    u = urlsplit(url)
    return u.scheme, u.hostname, u.port or (443 if u.scheme == "https" else 80)


class HttpTransport:
    def __init__(self, config, authentication):
        self.config, self.auth = config, authentication

    def validate_url(self, url):
        try:
            require(isinstance(url, str) and len(url) <= 8192 and not any(c in url for c in "\r\n\x00"), "UNSAFE_URL")
            u = urlsplit(url)
            self.validate_scheme(u.scheme)
            require(
                u.hostname
                and u.hostname.lower() in self.config.hosts
                and not u.username
                and not u.password
                and not u.fragment,
                "UNSAFE_URL",
            )
            return u
        except (ValueError, UnicodeError):
            raise AttachmentError("UNSAFE_URL", blocked=True) from None

    def validate_scheme(self, scheme):
        if scheme == "https":
            return
        require(self.config.private_network, "UNSAFE_URL")
        require(scheme == "http", "UNSAFE_URL")

    def open(self, url):
        start_origin = origin(url)
        for _ in range(6):
            u = self.validate_url(url)
            port = u.port or (443 if u.scheme == "https" else 80)
            addresses = socket.getaddrinfo(u.hostname, port, type=socket.SOCK_STREAM)
            require(bool(addresses), "DNS_FAILED", blocked=False)
            if not self.config.private_network:
                require(all(ipaddress.ip_address(a[4][0]).is_global for a in addresses), "UNSAFE_URL")
            pinned_ip = addresses[0][4][0]
            conn = (
                http.client.HTTPSConnection(
                    u.hostname, port, timeout=self.config.timeout, context=ssl.create_default_context()
                )
                if u.scheme == "https"
                else http.client.HTTPConnection(u.hostname, port, timeout=self.config.timeout)
            )
            # Preserve TLS SNI/certificate validation and Host, but connect only to a checked IP.
            conn._create_connection = lambda address, timeout, source_address=None, pinned_ip=pinned_ip, port=port: (
                socket.create_connection((pinned_ip, port), timeout, source_address)
            )
            headers = {"Accept-Encoding": "identity"}
            # Only the first configured host receives the instance credential.
            # Other allowlisted hosts can serve public/signed redirect targets.
            if origin(url) == start_origin and u.hostname.lower() == self.config.hosts[0]:
                headers.update(self.auth.headers())
            target = quote(u.path or "/", safe="/%:@!$&'()*+,;=-._~")
            if u.query:
                target += "?" + quote(u.query, safe="=&%+:@!$'()*+,;/?-._~")
            try:
                conn.request("GET", target, headers=headers)
                response = conn.getresponse()
                if response.status in (301, 302, 303, 307, 308):
                    location = response.getheader("Location")
                    response.close()
                    conn.close()
                    require(bool(location), "INVALID_REDIRECT")
                    url = urljoin(url, location)
                    continue
                if response.status != 200:
                    status = response.status
                    response.close()
                    conn.close()
                    raise AttachmentError(
                        "DOWNLOAD_HTTP_" + str(status), blocked=status not in (408, 429) and status < 500
                    )
                return conn, response
            except Exception:
                conn.close()
                raise
        raise AttachmentError("TOO_MANY_REDIRECTS", blocked=True)

    def json(self, url):
        conn, response = self.open(url)
        try:
            data = response.read(1024 * 1024 + 1)
            require(len(data) <= 1024 * 1024, "INVALID_SOURCE_METADATA")
            value = json.loads(data)
            require(isinstance(value, dict), "INVALID_SOURCE_METADATA")
            return value
        finally:
            response.close()
            conn.close()


class ProviderAdapter:
    def __init__(self, config, transport):
        self.config, self.transport = config, transport

    def fetch_google_metadata(self, file_id):
        url = (
            "https://www.googleapis.com/drive/v3/files/"
            + file_id
            + "?fields=id,md5Checksum,size,mimeType&supportsAllDrives=true"
        )
        for attempt in range(self.config.attempts):
            try:
                return self.transport.json(url)
            except Exception as error:
                failure = classify_provider_metadata_error(error)
                if isinstance(failure, AttachmentFatalError):
                    raise failure from None
                if failure.blocked:
                    raise failure from None
                if attempt + 1 == self.config.attempts:
                    raise failure from None
            time.sleep(0.2 * 2**attempt)
        raise AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error)

    def resolve(self, item, expected_key):
        provider = self.config.provider
        try:
            if provider == "google_drive":
                fid = str(item["id"])
                require(re.fullmatch(r"[A-Za-z0-9_-]{1,256}", fid), "INVALID_SOURCE_METADATA")
                # The cataloguer may store the original view/download URL. Validate its file ID,
                # then use the stable Drive API media endpoint rather than downloading HTML.
                u = urlsplit(item["url"])
                require(u.scheme == "https" and not u.username and not u.password, "UNSAFE_URL")
                if u.hostname == "drive.google.com":
                    m = re.search(r"/file/d/([A-Za-z0-9_-]+)(?:/|$)", u.path)
                    found = m[1] if m else parse_qs(u.query).get("id", [None])[0]
                elif u.hostname == "www.googleapis.com":
                    m = re.fullmatch(r"/drive/v3/files/([A-Za-z0-9_-]+)", u.path)
                    found = m[1] if m else None
                else:
                    found = None
                require(found == fid, "FILE_ID_MISMATCH")
                version = item["md5Checksum"]
                require(isinstance(version, str) and re.fullmatch(r"[0-9a-f]{32}", version), "UNSUPPORTED_FILE_VERSION")
                metadata = self.fetch_google_metadata(fid)
                require(
                    metadata.get("id") == fid
                    and metadata.get("md5Checksum") == version
                    and str(metadata.get("size")) == str(item["size"]),
                    "FILE_VERSION_CHANGED",
                )
                result = Attachment(
                    fid,
                    version,
                    "https://www.googleapis.com/drive/v3/files/" + fid + "?alt=media&supportsAllDrives=true",
                    int(item["size"]),
                    version,
                )
            elif provider == "jira":
                result = Attachment(str(item["id"]), "immutable-v1", item["content"], int(item["size"]))
            elif provider == "confluence":
                base = item["_links"]["base"]
                url = urljoin(base.rstrip("/") + "/", item["_links"]["download"])
                version = item["version"]["number"]
                require(type(version) is int and version > 0, "INVALID_SOURCE_METADATA")
                parts = urlsplit(url)
                query = [(k, v) for k, v in parse_qsl(parts.query, keep_blank_values=True) if k != "version"]
                query.append(("version", str(version)))
                url = urlunsplit((parts.scheme, parts.netloc, parts.path, urlencode(query), parts.fragment))
                result = Attachment(
                    str(item["id"]), str(item["version"]["number"]), url, int(item["extensions"]["fileSize"])
                )
            elif provider == "slack":
                updated = item.get("updated")
                if type(updated) is int and updated > 0:
                    version = str(updated)
                elif (
                    item.get("mode") == "hosted" and item.get("editable") is False and item.get("is_external") is False
                ):
                    version = "immutable-v1"
                else:
                    raise AttachmentError("UNSUPPORTED_FILE_VERSION", blocked=True)
                result = Attachment(str(item["id"]), version, item["url_private_download"], int(item["size"]))
            else:
                result = Attachment(
                    str(item["id"]), str(item["version"]), item["url"], int(item["size"]), item.get("md5Checksum")
                )
            require(
                result.file_id and result.version and result.size >= 0 and result.size <= self.config.max_bytes,
                "INVALID_FILE_SIZE",
            )
            require(result.key(provider) == expected_key, "FILE_VERSION_CHANGED")
            self.transport.validate_url(result.url)
            return result
        except AttachmentError:
            raise
        except (KeyError, ValueError, TypeError, AttributeError):
            raise AttachmentError("INVALID_SOURCE_METADATA", blocked=True) from None


def classify_provider_metadata_error(error):
    if is_invalid_provider_metadata(error):
        return AttachmentMetadataError("INVALID_SOURCE_METADATA", blocked=True)
    failure = classify_download_error(error)
    if isinstance(failure, AttachmentDownloadError):
        return AttachmentMetadataError(failure.code, blocked=failure.blocked)
    return failure


def is_invalid_provider_metadata(error):
    if isinstance(error, ValueError):
        return True
    if not isinstance(error, AttachmentError):
        return False
    return error.code == "INVALID_SOURCE_METADATA"


def validate_staging_space(path, required):
    try:
        free = shutil.disk_usage(path).free
    except OSError:
        raise AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error) from None
    if free <= required + STAGING_RESERVE_BYTES:
        raise AttachmentFatalError("INSUFFICIENT_STAGING_SPACE", FailureType.transient_error)


def cleanup_failed_download(work, error):
    try:
        shutil.rmtree(work)
    except OSError:
        # Cancellation must still propagate even when cleanup cannot finish.
        if isinstance(error, Exception):
            raise AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error) from None


def create_download_directory(staging_root, expected_size):
    work = None
    try:
        root = Path(staging_root).resolve(strict=True)
        if not root.is_dir():
            raise AttachmentFatalError("INVALID_STAGING_ROOT", FailureType.config_error)
        if root == Path("/"):
            raise AttachmentFatalError("INVALID_STAGING_ROOT", FailureType.config_error)
        validate_staging_space(root, expected_size)
        work = Path(tempfile.mkdtemp(prefix="attachment-", dir=root))
        os.chmod(work, 0o700)
        return work
    except BaseException as error:
        if work is not None:
            cleanup_failed_download(work, error)
        if isinstance(error, AttachmentFatalError):
            raise
        if isinstance(error, (FileNotFoundError, NotADirectoryError)):
            raise AttachmentFatalError("INVALID_STAGING_ROOT", FailureType.config_error) from None
        if isinstance(error, OSError):
            raise AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error) from None
        if isinstance(error, Exception):
            raise AttachmentFatalError("SOURCE_OPERATION_FAILED", FailureType.system_error) from None
        raise


def validate_download_deadline(deadline):
    if time.monotonic() >= deadline:
        raise AttachmentDownloadError("DOWNLOAD_TIMEOUT")


def validate_transfer_encoding(transfer, declared):
    if transfer is None:
        return
    if transfer.lower() != "chunked":
        raise AttachmentDownloadError("DOWNLOAD_FAILED", blocked=True)
    # Reject ambiguous framing instead of trusting one of two conflicting headers.
    if declared is not None:
        raise AttachmentDownloadError("DOWNLOAD_FAILED", blocked=True)


def parse_content_length(response, max_bytes):
    encoding = response.getheader("Content-Encoding", "identity")
    if encoding not in ("identity", ""):
        raise AttachmentDownloadError("UNSUPPORTED_CONTENT_ENCODING", blocked=True)
    transfer = response.getheader("Transfer-Encoding")
    declared = response.getheader("Content-Length")
    validate_transfer_encoding(transfer, declared)
    if declared is None:
        return None
    if not re.fullmatch(r"[0-9]{1,20}", declared):
        raise AttachmentDownloadError("DOWNLOAD_FAILED", blocked=True)
    size = int(declared)
    if size > max_bytes:
        raise AttachmentDownloadError("INVALID_FILE_SIZE", blocked=True)
    return size


def open_download_response(transport, url):
    try:
        return transport.open(url)
    except Exception as error:
        raise classify_download_error(error) from None


def read_download_chunk(response, deadline):
    validate_download_deadline(deadline)
    try:
        chunk = response.read(DOWNLOAD_CHUNK_BYTES)
    except Exception as error:
        raise classify_download_error(error) from None
    validate_download_deadline(deadline)
    return chunk


def validate_download_length(count, declared):
    if declared is None:
        return
    if count != declared:
        raise AttachmentDownloadError("DOWNLOAD_TRUNCATED")


def validate_download_checksum(actual, expected):
    if expected is None:
        return
    if actual != expected:
        raise AttachmentDownloadError("FILE_VERSION_CHANGED", blocked=True)


def write_download_response(response, partial, attachment, max_bytes, deadline):
    declared = parse_content_length(response, max_bytes)
    if declared is not None:
        validate_staging_space(partial.parent, declared)
    count, digest, md5 = 0, hashlib.sha256(), hashlib.md5()
    try:
        fd = os.open(partial, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "wb") as handle:
            while True:
                chunk = read_download_chunk(response, deadline)
                if not chunk:
                    break
                count += len(chunk)
                if count > max_bytes:
                    raise AttachmentDownloadError("INVALID_FILE_SIZE", blocked=True)
                validate_staging_space(partial.parent, len(chunk))
                handle.write(chunk)
                digest.update(chunk)
                md5.update(chunk)
            validate_download_length(count, declared)
            validate_download_checksum(md5.hexdigest(), attachment.md5)
            handle.flush()
            os.fsync(handle.fileno())
        return count, digest.hexdigest()
    except OSError:
        # Network OSErrors are already typed by read_download_chunk; these are local I/O.
        raise AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error) from None


def download_once(config, transport, attachment, work, deadline):
    partial, ready = work / "payload.partial", work / "payload.ready"
    conn, response = open_download_response(transport, attachment.url)
    try:
        size, digest = write_download_response(response, partial, attachment, config.max_bytes, deadline)
        try:
            os.replace(partial, ready)
        except OSError:
            raise AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error) from None
        return ready, size, digest
    finally:
        try:
            response.close()
        finally:
            conn.close()


def remove_partial_download(work):
    try:
        (work / "payload.partial").unlink(missing_ok=True)
    except OSError:
        raise AttachmentFatalError("STAGING_IO_FAILED", FailureType.system_error) from None


def download_file(config, transport, attachment, staging_root):
    work = create_download_directory(staging_root, attachment.size)
    deadline = time.monotonic() + DOWNLOAD_BUDGET_SECONDS
    try:
        for attempt in range(config.attempts):
            validate_download_deadline(deadline)
            try:
                return download_once(config, transport, attachment, work, deadline)
            except AttachmentDownloadError as error:
                remove_partial_download(work)
                if error.blocked:
                    raise
                if attempt + 1 == config.attempts:
                    raise
                validate_download_deadline(deadline)
                time.sleep(min(0.2 * 2**attempt, max(0, deadline - time.monotonic())))
        raise AttachmentDownloadError("DOWNLOAD_FAILED")
    except BaseException as error:
        cleanup_failed_download(work, error)
        if isinstance(error, Exception):
            raise classify_download_error(error) from None
        raise
