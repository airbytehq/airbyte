# Copyright (c) 2026 Airbyte, Inc., all rights reserved.

from unittest import TestCase

import freezegun

from airbyte_cdk.models import SyncMode
from airbyte_cdk.test.mock_http import HttpMocker
from airbyte_cdk.test.mock_http.response_builder import (
    FieldPath,
    create_record_builder,
    create_response_builder,
    find_template,
)

from .config import START_DATE_EPOCH
from .request_builder import get_account_request, get_campaigns_request
from .response_builder import get_account_response
from .utils import config, read_output


_STATUSES = ["ACTIVE", "ARCHIVED"]
_FIELDS = [
    "account_id",
    "adlabels",
    "bid_strategy",
    "boosted_object_id",
    "budget_rebalance_flag",
    "budget_remaining",
    "buying_type",
    "daily_budget",
    "created_time",
    "configured_status",
    "effective_status",
    "id",
    "issues_info",
    "lifetime_budget",
    "name",
    "objective",
    "smart_promotion_type",
    "source_campaign_id",
    "special_ad_category",
    "special_ad_category_country",
    "spend_cap",
    "start_time",
    "status",
    "stop_time",
    "updated_time",
]


@freezegun.freeze_time("2023-01-10T00:00:00Z")
class TestCampaignsSourceCampaignId(TestCase):
    """`source_campaign_id` is a Graph API ID (a numeric string, around 1.2e17 today).

    It must reach the destination unchanged. When the schema typed it as `number`,
    schema normalization ran it through `float()`, which is exact only up to 2^53,
    so real IDs lost their last digits (oncall #14000).
    """

    def _read_source_campaign_id(self, http_mocker: HttpMocker, api_value: str):
        http_mocker.get(get_account_request().build(), get_account_response())
        filters = [
            {"field": "campaign.effective_status", "operator": "IN", "value": _STATUSES},
            {"field": "campaign.updated_time", "operator": "GREATER_THAN", "value": START_DATE_EPOCH},
        ]
        template = find_template("campaigns", __file__)
        record = create_record_builder(
            response_template=template,
            records_path=FieldPath("data"),
            record_cursor_path=FieldPath("updated_time"),
        ).with_field(FieldPath("source_campaign_id"), api_value)
        http_mocker.get(
            get_campaigns_request().with_limit(100).with_filtering(filters).with_fields(_FIELDS).with_summary().build(),
            create_response_builder(response_template=template, records_path=FieldPath("data")).with_record(record).build(),
        )
        output = read_output(
            config_builder=config().with_campaign_statuses(_STATUSES),
            stream_name="campaigns",
            sync_mode=SyncMode.incremental,
        )
        assert len(output.records) == 1
        return output.records[0].record.data["source_campaign_id"]

    @HttpMocker()
    def test_large_source_campaign_id_is_emitted_exactly(self, http_mocker: HttpMocker):
        # Value from the oncall report; float() turns it into 120237853491710160.
        assert self._read_source_campaign_id(http_mocker, "120237853491710165") == "120237853491710165"

    @HttpMocker()
    def test_uncopied_campaign_keeps_zero_source_campaign_id(self, http_mocker: HttpMocker):
        assert self._read_source_campaign_id(http_mocker, "0") == "0"
