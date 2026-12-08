# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

import re
from typing import Any

from airbyte_cdk.models import FailureType
from airbyte_cdk.sources.declarative.validators.validation_strategy import ValidationStrategy
from airbyte_cdk.utils import AirbyteTracedException


class OktaDomainValidation(ValidationStrategy):
    """Validates the tenant label used in Okta request hosts.

    URL templates append `.okta.com`, so the domain pattern in manifest.yaml must enforce the same label rule.
    """

    def validate(self, value: Any) -> None:
        if not isinstance(value, str) or not re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", value):
            raise AirbyteTracedException(
                message="Invalid domain. Enter a single Okta tenant name with letters, digits, and internal hyphens.",
                failure_type=FailureType.config_error,
            )
