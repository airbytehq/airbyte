# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from airbyte_cdk.test.mock_http import HttpRequest
from airbyte_cdk.test.mock_http.request import ANY_QUERY_PARAMS
from unit_tests.conftest import CONFIG


class DatadogRequestBuilder:
    """Builds the request a test expects. A request matches only when its query parameters are exactly these."""

    @classmethod
    def audit_logs_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v2/audit/events")

    @classmethod
    def dashboards_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v1/dashboard")

    @classmethod
    def downtimes_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v1/downtime")

    @classmethod
    def incident_teams_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v2/teams")

    @classmethod
    def incidents_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v2/incidents")

    @classmethod
    def logs_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v2/logs/events")

    @classmethod
    def metric_timeseries_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v1/query")

    @classmethod
    def metrics_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v2/metrics")

    @classmethod
    def monitors_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v1/monitor")

    @classmethod
    def service_level_objectives_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v1/slo")

    @classmethod
    def synthetic_tests_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v1/synthetics/tests")

    @classmethod
    def users_endpoint(cls) -> "DatadogRequestBuilder":
        return cls("v2/users")

    def __init__(self, path: str) -> None:
        self._path = path
        self._host = f"api.{CONFIG['site']}"
        self._query_params: dict[str, str] = {}
        self._any_query_params = False

    def with_host(self, host: str) -> "DatadogRequestBuilder":
        self._host = host
        return self

    def with_query_param(self, name: str, value: str | int) -> "DatadogRequestBuilder":
        self._query_params[name] = str(value)
        return self

    def with_any_query_params(self) -> "DatadogRequestBuilder":
        self._any_query_params = True
        return self

    def build(self) -> HttpRequest:
        return HttpRequest(
            url=f"https://{self._host}/api/{self._path}",
            query_params=ANY_QUERY_PARAMS if self._any_query_params else self._query_params or None,
            headers={"DD-API-KEY": CONFIG["api_key"], "DD-APPLICATION-KEY": CONFIG["application_key"]},
        )
