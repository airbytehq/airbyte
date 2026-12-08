# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import re
from typing import Any

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.validators.validation_strategy import ValidationStrategy
from airbyte_cdk.utils import AirbyteTracedException


class ZendeskSubdomainValidation(ValidationStrategy):
    """Validates the tenant label used in Zendesk request hosts."""

    def validate(self, value: Any) -> None:
        if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", value):
            raise AirbyteTracedException(
                message="Invalid subdomain. Enter only your Zendesk subdomain, for example 'acme' for acme.zendesk.com.",
                failure_type=FailureType.config_error,
            )
