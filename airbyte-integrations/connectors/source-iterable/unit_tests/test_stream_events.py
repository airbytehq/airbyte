#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

import json

import pytest
import responses
from conftest import read_partitions
from source_iterable.source import SourceIterable


@pytest.mark.parametrize(
    "response_objects,expected_objects,jsonl_body",
    [
        (
            [
                {
                    "createdAt": "2021",
                    "signupSource": "str",
                    "emailListIds": [1],
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "202"},
                    "_type": "str",
                    "messageTypeIds": [],
                    "channelIds": [],
                    "email": "test@mail.com",
                    "profileUpdatedAt": "2021",
                },
                {
                    "productRecommendationCount": 1,
                    "campaignId": 1,
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "2021"},
                    "contentId": 1,
                    "_type": "1",
                    "messageId": "1",
                    "messageBusId": "1",
                    "templateId": 1,
                    "createdAt": "2021",
                    "messageTypeId": 1,
                    "catalogCollectionCount": 1,
                    "catalogLookupCount": 0,
                    "email": "test@mail.com",
                    "channelId": 1,
                },
                {
                    "createdAt": "2021",
                    "campaignId": 1,
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "2021"},
                    "_type": "str",
                    "messageId": "1",
                    "templateId": 1,
                    "recipientState": "str",
                    "email": "test@mail.com",
                },
                {
                    "unsubSource": "str",
                    "createdAt": "2021",
                    "emailListIds": [],
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "2021"},
                    "_type": "str",
                    "messageId": "1",
                    "messageTypeIds": [],
                    "channelIds": [1],
                    "templateId": 1,
                    "recipientState": "str",
                    "email": "test@mail.com",
                },
            ],
            [],
            False,
        ),
        (
            [
                {
                    "createdAt": "2021",
                    "signupSource": "str",
                    "emailListIds": [1],
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "202"},
                    "_type": "str",
                    "messageTypeIds": [],
                    "channelIds": [],
                    "email": "test@mail.com",
                    "profileUpdatedAt": "2021",
                }
            ],
            [],
            False,
        ),
        (
            [
                {
                    "createdAt": "2021",
                    "signupSource": "str",
                    "emailListIds": [1],
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "202"},
                    "_type": "str",
                    "messageTypeIds": [],
                    "channelIds": [],
                    "email": "test@mail.com",
                    "profileUpdatedAt": "2021",
                },
                {
                    "productRecommendationCount": 1,
                    "campaignId": 1,
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "2021"},
                    "contentId": 1,
                    "_type": "1",
                    "messageId": "1",
                    "messageBusId": "1",
                    "templateId": 1,
                    "createdAt": "2021",
                    "messageTypeId": 1,
                    "catalogCollectionCount": 1,
                    "catalogLookupCount": 0,
                    "email": "test@mail.com",
                    "channelId": 1,
                },
            ],
            [
                {
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "202"},
                    "_type": "str",
                    "createdAt": "2021",
                    "email": "test@mail.com",
                    "data": {
                        "signupSource": "str",
                        "emailListIds": [1],
                        "messageTypeIds": [],
                        "channelIds": [],
                        "profileUpdatedAt": "2021",
                    },
                },
                {
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "2021"},
                    "_type": "1",
                    "createdAt": "2021",
                    "email": "test@mail.com",
                    "data": {
                        "productRecommendationCount": 1,
                        "campaignId": 1,
                        "contentId": 1,
                        "messageId": "1",
                        "messageBusId": "1",
                        "templateId": 1,
                        "messageTypeId": 1,
                        "catalogCollectionCount": 1,
                        "catalogLookupCount": 0,
                        "channelId": 1,
                    },
                },
            ],
            True,
        ),
        (
            [
                {
                    "createdAt": "2021",
                    "signupSource": "str",
                    "emailListIds": [1],
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "202"},
                    "_type": "str",
                    "messageTypeIds": [],
                    "channelIds": [],
                    "email": "test@mail.com",
                    "profileUpdatedAt": "2021",
                }
            ],
            [
                {
                    "itblInternal": {"documentUpdatedAt": "2021", "documentCreatedAt": "202"},
                    "_type": "str",
                    "createdAt": "2021",
                    "email": "test@mail.com",
                    "data": {
                        "signupSource": "str",
                        "emailListIds": [1],
                        "messageTypeIds": [],
                        "channelIds": [],
                        "profileUpdatedAt": "2021",
                    },
                }
            ],
            True,
        ),
    ],
)
def test_events_parse_response(response_objects, expected_objects, jsonl_body, config):
    if jsonl_body:
        response_body = "\n".join([json.dumps(obj) for obj in response_objects])
    else:
        response_body = json.dumps(response_objects)

    records = _read_events(config, response_body)

    if jsonl_body:
        assert records == expected_objects
    else:
        # The earlier CDK raised a TypeError for a JSON array body. The `DpathExtractor` of CDK 7 reads each item of a
        # top-level JSON array as a record, so the records are the same as for the JSON Lines body.
        assert records == _read_events(config, "\n".join([json.dumps(obj) for obj in response_objects]))
        assert len(records) == len(response_objects)


def _read_events(config, response_body):
    # The parent `list_users` stream can read its response from the request cache, so not every mock is called.
    with responses.RequestsMock(assert_all_requests_are_fired=False) as mocked:
        mocked.get("https://api.iterable.com/api/lists", json={"lists": [{"id": 111111}]})
        mocked.get("https://api.iterable.com/api/lists/getUsers?listId=111111", body="user1")
        mocked.get("https://api.iterable.com/api/export/userEvents?includeCustomEvents=true&email=user1", body=response_body)
        stream = next(filter(lambda x: x.name == "events", SourceIterable(config=config).streams(config=config)))
        records = [record.data for record in read_partitions(stream)]
        assert [call.request.url for call in mocked.calls if "export/userEvents" in call.request.url]
        return records
