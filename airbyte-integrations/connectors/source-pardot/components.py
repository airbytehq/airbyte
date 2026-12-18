# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from http import HTTPStatus

import requests

from airbyte_cdk.sources.streams.http.error_handlers import BackoffStrategy


class UnauthorizedBackoffStrategy(BackoffStrategy):
    def backoff_time(self, response_or_exception: requests.Response | requests.RequestException | None, attempt_count: int) -> float | None:
        if isinstance(response_or_exception, requests.Response) and response_or_exception.status_code == HTTPStatus.UNAUTHORIZED:
            return 1.0
        return None
