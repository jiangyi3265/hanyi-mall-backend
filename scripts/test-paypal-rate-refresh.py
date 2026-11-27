import importlib.util
from pathlib import Path
import tempfile
import unittest
import datetime as dt

spec = importlib.util.spec_from_file_location('rates', str(Path(__file__).with_name('paypal-rate-refresh.py')))
rates = importlib.util.module_from_spec(spec)
spec.loader.exec_module(rates)
NOW = dt.datetime(2026, 10, 11, 12, tzinfo=dt.timezone.utc)


def document(date='2026-10-09', usd='1.1206', cny='7.4992'):
    return ('<Envelope><Cube><Cube time="{}"><Cube currency="USD" rate="{}"/>'
            '<Cube currency="CNY" rate="{}"/></Cube></Cube></Envelope>').format(date, usd, cny).encode()


class ReferenceTests(unittest.TestCase):
    def test_cross_rate_without_markup_and_weekend_reference(self):
        quote, day = rates.parse_reference(document(), NOW)
        self.assertEqual(str(quote), '0.1494292725')
        self.assertEqual(day.day, 9)

    def test_reject_stale_future_missing_malformed_and_entity_document(self):
        for payload in (document('2026-10-04'), document('2026-10-12'), document(usd='NaN'),
                        document(cny='0'), b'<Envelope/>', b'<!DOCTYPE x><Envelope/>',
                        document().replace(b'currency="USD"', b'currency="CNY"')):
            with self.subTest(payload=payload):
                with self.assertRaises(ValueError):
                    rates.parse_reference(payload, NOW)

    def test_refresh_is_atomic_and_failure_keeps_previous_quote(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'rates.properties'
            result = rates.refresh(path, document(), NOW)
            before = path.read_bytes()
            self.assertEqual(result['markup'], '0')
            self.assertIn(b'PAYPAL_RATE_CHECKED_AT=2026-10-11T12:00:00Z', before)
            with self.assertRaises(ValueError):
                rates.refresh(path, document('2026-10-08'), NOW)
            self.assertEqual(before, path.read_bytes())
            with self.assertRaises(ValueError):
                rates.refresh(path, document(cny='NaN'), NOW)
            self.assertEqual(before, path.read_bytes())


if __name__ == '__main__':
    unittest.main()
