#
# Copyright (c) 2024 Airbyte, Inc., all rights reserved.
#

from dataclasses import dataclass
from typing import Iterable

from airbyte_cdk.sources.declarative.partition_routers.single_partition_router import SinglePartitionRouter
from airbyte_cdk.sources.declarative.types import Config, StreamSlice
from airbyte_cdk.sources.streams.concurrent.abstract_stream import AbstractStream


@dataclass
class SubscriptionUsagePartitionRouter(SinglePartitionRouter):
    plans_stream: AbstractStream
    subscriptions_stream: AbstractStream
    config: Config

    def stream_slices(self) -> Iterable[StreamSlice]:
        """
        This stream is sliced per `subscription_id` and day, as well as `billable_metric_id`
        if a grouping key is provided. This is because the API only supports a
        single billable_metric_id per API call when using a group_by param.

        """
        subscriptions_stream = self.subscriptions_stream
        plans_stream = self.plans_stream

        # if using a group_by key, populate prices_by_plan_id so that each
        # billable metric will get its own slice
        if self.config.get("subscription_usage_grouping_key"):
            metric_ids_by_plan_id = {}

            for plan in (record.data for partition in plans_stream.generate_partitions() for record in partition.read()):
                # if a plan_id filter is specified, skip any plan that doesn't match
                if self.config.get("plan_id") and plan["id"] != self.config.get("plan_id"):
                    continue

                prices = plan.get("prices", [])
                # fixed-fee prices have no billable metric, and Orb rejects a group_by request without a billable_metric_id
                metric_ids = [(price.get("billable_metric") or {}).get("id") for price in prices]
                metric_ids_by_plan_id[plan["id"]] = [metric_id for metric_id in metric_ids if metric_id]

        for subscription in (record.data for partition in subscriptions_stream.generate_partitions() for record in partition.read()):
            subscription_id = subscription["id"]
            subscription_plan_id = subscription["plan_id"]

            # if filtering subscription usage by plan ID, skip any subscription that doesn't match the plan_id
            if self.config.get("plan_id") and subscription_plan_id != self.config.get("plan_id"):
                continue

            slice = {
                "subscription_id": subscription_id,
            }

            # if using a group_by key, yield one slice per billable_metric_id.
            # otherwise, yield slices without a billable_metric_id because
            # each API call will return usage broken down by billable metric
            # when grouping isn't used.
            if self.config.get("subscription_usage_grouping_key"):
                metric_ids = metric_ids_by_plan_id.get(subscription_plan_id)
                if metric_ids is not None:
                    for metric_id in metric_ids:
                        # self.logger.warning("stream_slices is about to yield the following slice: %s", slice)
                        yield StreamSlice(partition={**slice, "billable_metric_id": metric_id}, cursor_slice={})
            else:
                # self.logger.warning("stream_slices is about to yield the following slice: %s", slice)
                yield StreamSlice(partition=slice, cursor_slice={})
