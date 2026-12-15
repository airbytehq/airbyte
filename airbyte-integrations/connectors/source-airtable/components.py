# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from dataclasses import replace

from requests import Response

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.requesters.error_handlers.default_error_handler import DefaultErrorHandler
from airbyte_cdk.sources.streams.http.error_handlers.response_models import ErrorResolution, ResponseAction


class AirtableErrorHandler(DefaultErrorHandler):
    def interpret_response(self, response_or_exception: Response | Exception | None) -> ErrorResolution:
        resolution = super().interpret_response(response_or_exception)
        if (
            resolution.response_action == ResponseAction.REFRESH_TOKEN_THEN_RETRY
            and self.config.get("credentials", {}).get("auth_method") == "api_key"
        ):
            return replace(resolution, response_action=ResponseAction.FAIL, failure_type=FailureType.config_error)
        return resolution
