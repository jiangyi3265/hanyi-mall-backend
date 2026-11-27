#!/usr/bin/env python3
"""Refresh the merchant-approved daily public CNY/USD quote; contains no credentials.

ECB reference rates are EUR based. USD/CNY is USD-per-EUR / CNY-per-EUR.
The resulting USD-per-CNY quote has no markup. Provider fees are independent.
Compatible with the production host's Python 3.6.
"""
import argparse
import datetime as dt
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import os
import ssl
from pathlib import Path
import tempfile
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

URL = 'https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml'
MAX_BYTES = 131072
UTC = dt.timezone.utc


def read_properties(path):
    if not path.exists():
        return {}
    if path.stat().st_size > 4096:
        raise ValueError('Existing rate file exceeds size limit')
    return dict(line.split('=', 1) for line in path.read_text(encoding='ascii').splitlines()
                if line and not line.startswith('#') and '=' in line)


def parse_reference(payload, now):
    if len(payload) > MAX_BYTES or b'<!DOCTYPE' in payload.upper() or b'<!ENTITY' in payload.upper():
        raise ValueError('Invalid reference document')
    root = ET.fromstring(payload)
    days = [node for node in root.iter() if node.tag.rsplit('}', 1)[-1] == 'Cube' and 'time' in node.attrib]
    if len(days) != 1:
        raise ValueError('Expected one daily reference date')
    day = dt.datetime.strptime(days[0].attrib['time'], '%Y-%m-%d').replace(tzinfo=UTC)
    age = now - day
    if age.total_seconds() < 0 or age >= dt.timedelta(days=7):
        raise ValueError('Public reference date is future or stale')
    rates = {}
    for node in days[0]:
        code = node.attrib.get('currency')
        if code not in ('USD', 'CNY'):
            continue
        if code in rates:
            raise ValueError('Duplicate currency')
        try:
            rate = Decimal(node.attrib['rate'])
        except (InvalidOperation, KeyError):
            raise ValueError('Malformed reference rate')
        if not rate.is_finite() or not Decimal('0.01') < rate < Decimal('1000'):
            raise ValueError('Reference rate outside allowed bounds')
        rates[code] = rate
    if set(rates) != {'USD', 'CNY'}:
        raise ValueError('Required currencies are missing')
    quote = (rates['USD'] / rates['CNY']).quantize(Decimal('0.0000000001'), rounding=ROUND_HALF_UP)
    if not Decimal('0.01') < quote < Decimal('1'):
        raise ValueError('CNY/USD quote outside allowed bounds')
    return quote, day


def refresh(path, payload, now):
    quote, day = parse_reference(payload, now)
    current = read_properties(path)
    publication = day.strftime('%Y-%m-%dT00:00:00Z')
    if current.get('PAYPAL_RATE_UPDATED_AT', '') > publication:
        raise ValueError('Refusing to replace a newer public reference')
    checked = now.strftime('%Y-%m-%dT%H:%M:%SZ')
    contents = ('# USD per 1 CNY; daily public reference; no merchant markup\n'
                'PAYPAL_CNY_TO_USD_RATE={}\nPAYPAL_RATE_UPDATED_AT={}\n'
                'PAYPAL_RATE_CHECKED_AT={}\nPAYPAL_RATE_SOURCE=ECB\n'
                'PAYPAL_RATE_SOURCE_URL={}\n').format(quote, publication, checked, URL)
    # Replace one complete file so readers never see mixed rates and dates.
    descriptor, temporary = tempfile.mkstemp(prefix='.paypal-rate-', dir=str(path.parent))
    try:
        with os.fdopen(descriptor, 'w', encoding='ascii') as output:
            os.chmod(temporary, 0o644)  # Public reference data only, no account secrets.
            output.write(contents)
            output.flush()
            os.fsync(output.fileno())
        os.replace(temporary, str(path))
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)
    return {'source': 'ECB', 'referenceDate': day.strftime('%Y-%m-%d'),
            'usdPerCny': str(quote), 'checkedAt': checked, 'markup': '0'}


def fetch(ca_file=None):
    request = urllib.request.Request(URL, headers={'User-Agent': 'HanyiPayPalReference/1.0'})
    context = ssl.create_default_context(cafile=ca_file)
    with urllib.request.urlopen(request, timeout=20, context=context) as response:
        target = urllib.parse.urlparse(response.geturl())
        if response.status != 200 or target.scheme != 'https' or target.hostname != 'www.ecb.europa.eu':
            raise ValueError('Unexpected reference source response')
        return response.read(MAX_BYTES + 1)


def main():
    import json
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', default='/var/lib/hanyi-paypal/paypal-rate.properties')
    parser.add_argument('--ca-file', help='Optional maintained public CA bundle for older OS trust stores')
    args = parser.parse_args()
    try:
        result = refresh(Path(args.output), fetch(args.ca_file), dt.datetime.now(UTC))
        print(json.dumps(result))
    except Exception as failure:
        # Keep the last valid file; application blocks quotes when publication/check age expires.
        print('Public rate refresh failed: ' + type(failure).__name__)
        raise SystemExit(1)


if __name__ == '__main__':
    main()
