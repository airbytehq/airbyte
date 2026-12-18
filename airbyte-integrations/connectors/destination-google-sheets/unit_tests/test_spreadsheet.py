#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#


from unittest.mock import MagicMock

import pytest
from destination_google_sheets.spreadsheet import GoogleSheets


class FakeWorksheet:
    def __init__(self, frozen_rows: int):
        self._frozen_rows = frozen_rows
        self.cols = 26
        self.calls = []

    @property
    def frozen_rows(self) -> int:
        return self._frozen_rows

    @frozen_rows.setter
    def frozen_rows(self, count: int):
        self.calls.append(("freeze", count))
        self._frozen_rows = count

    def resize(self, rows: int, cols: int):
        self.calls.append(("resize", rows, cols))

    def clear(self):
        self.calls.append(("clear",))


@pytest.mark.parametrize(
    "frozen_rows, expected_calls",
    [
        (0, [("resize", 2, 26), ("clear",)]),
        (1, [("resize", 2, 26), ("clear",)]),
        (2, [("freeze", 1), ("resize", 2, 26), ("clear",)]),
        (5, [("freeze", 1), ("resize", 2, 26), ("clear",)]),
    ],
)
def test_clean_worksheet_deletes_rows_before_clearing(frozen_rows, expected_calls):
    worksheet = FakeWorksheet(frozen_rows)
    client = MagicMock()
    client.open_by_key.return_value.worksheet_by_title.return_value = worksheet

    GoogleSheets(client, "spreadsheet_id").clean_worksheet("stream")

    assert worksheet.calls == expected_calls
