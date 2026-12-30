#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#
import logging
from typing import Optional

import requests


logger = logging.getLogger("airbyte")

# Seconds to wait for a connection, and for each next part of the body
REQUEST_TIMEOUT = 60


def query_endpoint(endpoint: str) -> Optional[requests.Response]:
    """Return the response of `https://<endpoint>`, or None when the request fails or the status is an error."""
    try:
        response = requests.get(f"https://{endpoint}", timeout=REQUEST_TIMEOUT)
    except requests.exceptions.RequestException as e:
        logger.warning(f"Failed to query {endpoint}: {e}")
        return None
    if not response.ok:
        logger.warning(f"Failed to query {endpoint}: HTTP status code {response.status_code}")
        return None
    return response
