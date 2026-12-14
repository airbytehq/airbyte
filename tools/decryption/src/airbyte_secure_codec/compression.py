"""Fixed gzip-before-encryption development contract; no legacy raw-payload fallback."""
import gzip
import zlib

from .codec import MAX_PAYLOAD_BYTES

MAX_COMPRESSED_BYTES = 17 * 1024 * 1024


class CompressionError(ValueError):
    def __init__(self):
        super().__init__("Invalid compressed payload")


def compress(payload: bytes) -> bytes:
    if not isinstance(payload, bytes) or not 0 < len(payload) <= MAX_PAYLOAD_BYTES:
        raise CompressionError()
    return gzip.compress(payload, compresslevel=6, mtime=0)


def decompress(payload: bytes, *, max_output_bytes=MAX_PAYLOAD_BYTES) -> bytes:
    if (type(max_output_bytes) is not int or not 0 < max_output_bytes <= MAX_PAYLOAD_BYTES
            or not isinstance(payload, bytes) or not 0 < len(payload) <= MAX_COMPRESSED_BYTES):
        raise CompressionError()
    try:
        stream = zlib.decompressobj(wbits=16 + zlib.MAX_WBITS)
        # Stop allocation at limit+1; never decompress first and check size afterwards.
        result = stream.decompress(payload, max_output_bytes + 1)
        if (not result or len(result) > max_output_bytes or not stream.eof
                or stream.unused_data or stream.unconsumed_tail):
            raise CompressionError()
        return result
    except zlib.error:
        raise CompressionError() from None
