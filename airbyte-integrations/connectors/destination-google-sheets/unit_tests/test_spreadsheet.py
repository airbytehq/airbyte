#
# Copyright (c) 2026 Airbyte, Inc., all rights reserved.
#


from unittest.mock import MagicMock, call

import pytest
from destination_google_sheets.spreadsheet import GoogleSheets


@pytest.mark.parametrize(
    "frozen_rows, expected_rows",
    [
        (0, 2),
        (1, 2),
        (2, 3),
        (5, 6),
    ],
)
def test_clean_worksheet_deletes_rows_before_clearing(frozen_rows, expected_rows):
    worksheet = MagicMock(frozen_rows=frozen_rows, cols=26)
    client = MagicMock()
    client.open_by_key.return_value.worksheet_by_title.return_value = worksheet

    GoogleSheets(client, "spreadsheet_id").clean_worksheet("stream")

    assert worksheet.mock_calls == [call.resize(rows=expected_rows, cols=26), call.clear()]
