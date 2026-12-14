import base64
import copy
import json
import unittest
from decimal import Decimal

from airbyte_secure_codec.envelope import JSON_PREFIX
from airbyte_secure_codec.reader import RowDecryptor, RowDecryptionError, ReaderMappingError, compile_mapping, strict_document
from fake_kms import FakeKek
from test_reader import REGISTRY, RAW_ID, CONNECTOR, encrypted, keyset_for


def mapping(path='/*/filename', aad='/attachments/*/filename', kind='auto'):
    return {'version': 2, 'dataset_id': 'dataset-v1', 'stream_id': 'issues-v1',
            'raw_id_column': '_airbyte_raw_id', 'fields': [
                {'field_id': 'filename-v1', 'column': 'attachments', 'storage': 'jsonb_node',
                 'path': path, 'aad_path': aad, 'type': kind, 'nullable': True, 'profile_ids': ['gcp-v1']}]}


def cell(value, index, kind='string'):
    blob = encrypted(value, kind=kind, field_id='filename-v1', path=f'/attachments/{index}/filename')
    return JSON_PREFIX + base64.b64encode(blob).decode(), keyset_for(blob)


class TreeReaderTest(unittest.TestCase):
    def test_array_matches_rebuild_document_preserve_null_missing_and_clear_siblings(self):
        first, keyset = cell('a.pdf', 0)
        fourth, _ = cell(Decimal('0.12345678901234567890'), 3, 'decimal')
        row = {'_airbyte_raw_id': RAW_ID, '_airbyte_encrypted_keyset': keyset,
               'attachments': [{'filename': first, 'new': 'clear'}, {'filename': None}, {}, {'filename': fourth}],
               'outside': 'enc:v2:unselected'}
        original = copy.deepcopy(row)
        kek = FakeKek(encrypt_allowed=False)
        reader = RowDecryptor(REGISTRY, mapping(), lambda _: kek)
        document = reader.decrypt_document(row)
        self.assertEqual('a.pdf', document['attachments'][0]['filename'])
        self.assertEqual(Decimal('0.12345678901234567890'), document['attachments'][3]['filename'])
        self.assertEqual({'filename': None}, document['attachments'][1])
        self.assertEqual({}, document['attachments'][2])
        self.assertEqual('clear', document['attachments'][0]['new'])
        self.assertEqual('enc:v2:unselected', document['outside'])
        self.assertEqual(original, row)
        matches = reader.decrypt_row(row)['filename-v1'].value
        self.assertEqual(['/0/filename', '/1/filename', '/2/filename', '/3/filename'], [m['path'] for m in matches])
        self.assertFalse(matches[2]['present'])
        self.assertEqual('decimal', matches[3]['type'])
        self.assertEqual(1, kek.decrypt_calls)
        self.assertEqual(0, kek.encrypt_calls)

    def test_swapping_array_ciphertexts_fails_authentication(self):
        first, keyset = cell('a.pdf', 0)
        second, _ = cell('b.pdf', 1)
        row = {'_airbyte_raw_id': RAW_ID, '_airbyte_encrypted_keyset': keyset,
               'attachments': [{'filename': second}, {'filename': first}]}
        with self.assertRaises(RowDecryptionError):
            RowDecryptor(REGISTRY, mapping(), lambda _: FakeKek(encrypt_allowed=False)).decrypt_document(row)

    def test_empty_null_missing_shapes_and_plaintext_at_selected_nodes(self):
        kek = FakeKek()
        reader = RowDecryptor(REGISTRY, mapping(), lambda _: kek)
        for value in ([], None):
            row = {'_airbyte_raw_id': RAW_ID, 'attachments': value}
            self.assertEqual(row, reader.decrypt_document(row))
            self.assertEqual([], reader.decrypt_row(row)['filename-v1'].value)
        for value in ({}, 'wrong', [{'filename': 'plaintext'}]):
            with self.assertRaises(RowDecryptionError):
                reader.decrypt_document({'_airbyte_raw_id': RAW_ID, 'attachments': value})
        self.assertEqual(0, kek.decrypt_calls)

    def test_mapping_rejects_wildcard_overlap_and_mismatched_aad_patterns(self):
        m = mapping()
        extra = dict(m['fields'][0], field_id='other-v1', path='/0/filename', aad_path='/attachments/0/filename')
        m['fields'].append(extra)
        with self.assertRaises(ReaderMappingError):
            compile_mapping(m, REGISTRY)
        with self.assertRaises(ReaderMappingError):
            compile_mapping(mapping(aad='/attachments/0/filename'), REGISTRY)
        m = mapping(kind='string');m['version'] = 1
        with self.assertRaises(ReaderMappingError):
            compile_mapping(m, REGISTRY)

    def test_kotlin_dynamic_nested_array_vectors(self):
        path = CONNECTOR / 'build/codec/kotlin-tree-vectors.json'
        self.assertTrue(path.exists(), 'Run Kotlin JsonTreePolicyTest first')
        fixture = strict_document(path.read_bytes())
        kek = FakeKek(encrypt_allowed=False)
        reader = RowDecryptor(fixture['registry'], fixture['mapping'], lambda _: kek)
        out = reader.decrypt_document(fixture['row'])
        expected = fixture['expected']
        for name in ('attachments', 'fields', 'clear'):
            if name == 'clear':
                # Unselected SQL columns are preserved exactly as provided by the DB API.
                self.assertEqual(expected[name], json.loads(out[name]))
            else:
                self.assertEqual(expected[name], out[name])
        values = out['fields']['groups']
        self.assertEqual(123456789012345678901234567890, values[0]['value'])
        self.assertIsInstance(values[1]['value'], Decimal)
        self.assertEqual('00123', values[2]['value'])
        self.assertIs(values[3]['value'], True)
        self.assertEqual(1, kek.decrypt_calls)
