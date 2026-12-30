#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import logging
from datetime import date, timedelta

from airbyte_cdk.utils.datetime_helpers import AirbyteDateTime, ab_datetime_now


logger = logging.getLogger("airbyte")


class DateInterval:
    """Simple date interval"""

    def __init__(self, start: date, end: date):
        self.start = start
        self.end = end

    def to_date_string(self, date_obj: date) -> str:
        """Convert date to string format expected by Facebook API"""
        return date_obj.strftime("%Y-%m-%d")

    def __str__(self):
        return f"DateInterval({self.start} to {self.end})"


# Facebook store metrics maximum of 37 months old. Any time range that
# older than 37 months from current date would result in 400 Bad request
# HTTP response.
# https://developers.facebook.com/docs/marketing-api/reference/ad-account/insights/#overview
DATA_RETENTION_PERIOD = 37
# 37 months span at least 1123 days (three 365-day years plus a 28-day February); in
# practice at least 1124, since four consecutive Februaries include a leap day (except
# around 2100). Subtract one more day as a buffer for timezone differences.
INSIGHTS_RETENTION_PERIOD = timedelta(days=1123 - 1)


def validate_start_date(start_date: AirbyteDateTime) -> AirbyteDateTime:
    today = AirbyteDateTime.from_datetime(ab_datetime_now())
    retention_date = today - INSIGHTS_RETENTION_PERIOD

    if start_date > today:
        message = f"The start date cannot be in the future. Set start date to today's date - {today}."
        logger.warning(message)
        return today
    elif start_date < retention_date:
        message = (
            f"The start date cannot be beyond {DATA_RETENTION_PERIOD} months from the current date. Set start date to {retention_date}."
        )
        logger.warning(message)
        return retention_date
    return start_date


def validate_end_date(start_date: AirbyteDateTime, end_date: AirbyteDateTime) -> AirbyteDateTime:
    if start_date > end_date:
        message = f"The end date must be after start date. Set end date to {start_date}."
        logger.warning(message)
        return start_date
    return end_date
