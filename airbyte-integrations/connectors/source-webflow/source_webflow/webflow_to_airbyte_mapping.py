#
# Copyright (c) 2023 Airbyte, Inc., all rights reserved.
#

from typing import Any, Mapping


# Image and File fields have the same value: {"fileId": "...", "url": "...", "alt": "..."}
ASSET_PROPERTIES: Mapping[str, Any] = {
    "fileId": {"type": ["null", "string"]},
    "url": {"type": ["null", "string"]},
    "alt": {"type": ["null", "string"]},
}


class WebflowToAirbyteMapping:
    """
    The following dictionary is used to convert the fields of a Webflow collection to an Airbyte-compatible json-schema
        Webflow types: https://developers.webflow.com/data/reference/cms/collections/get
        Webflow values: https://developers.webflow.com/data/reference/field-types-item-values
        Airbyte/json-schema: https://docs.airbyte.com/understanding-airbyte/supported-data-types/

    `ExtFileRef` is not in the dictionary, because Webflow does not document the format of its value.
    """

    webflow_to_airbyte_mapping: Mapping[str, Mapping[str, Any]] = {
        "Color": {"type": ["null", "string"]},
        "DateTime": {"type": ["null", "string"], "format": "date-time"},
        "Email": {"type": ["null", "string"]},
        "File": {"type": ["null", "object"], "additionalProperties": True, "properties": ASSET_PROPERTIES},
        "Image": {"type": ["null", "object"], "additionalProperties": True, "properties": ASSET_PROPERTIES},
        "Link": {"type": ["null", "string"]},
        "MultiImage": {
            "type": ["null", "array"],
            "items": {"type": ["null", "object"], "additionalProperties": True, "properties": ASSET_PROPERTIES},
        },
        "MultiReference": {"type": ["null", "array"], "items": {"type": ["null", "string"]}},
        "Number": {"type": ["null", "number"]},
        "Option": {"type": ["null", "string"]},
        "Phone": {"type": ["null", "string"]},
        "PlainText": {"type": ["null", "string"]},
        "Reference": {"type": ["null", "string"]},
        "RichText": {"type": ["null", "string"]},
        "Switch": {"type": ["null", "boolean"]},
        "VideoLink": {"type": ["null", "string"]},
    }
