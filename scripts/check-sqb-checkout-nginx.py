"""Exercise the cashier redirect in a disposable loopback-only Nginx process.

Never reloads the site's Nginx, follows provider redirects, or creates payments.
Run on a Linux host with Nginx installed: python3 check-sqb-checkout-nginx.py CONFIG
For an isolated remote run, SQB_CHECKOUT_TEST_BLOCK can supply the same location block.
"""
import http.client
import json
import os
from pathlib import Path
import shutil
import socket
import subprocess
import sys
import tempfile
import time


def location_block(text):
    start = text.index('    location = /payment-checkout.html {')
    end = text.index('\n    }', start) + len('\n    }')
    return text[start:end]


def main():
    block = os.environ.get('SQB_CHECKOUT_TEST_BLOCK')
    if not block:
        block = location_block(Path(sys.argv[1]).read_text(encoding='utf-8'))
    executable = shutil.which('nginx')
    if not executable:
        candidate = Path('/www/server/nginx/sbin/nginx')
        if candidate.is_file():
            executable = str(candidate)
    if not executable:
        raise RuntimeError('Nginx binary required')
    version = subprocess.run([executable, '-V'], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE).stderr.decode()
    # Some builds require their bundled Lua runtime even for a simple redirect.
    # Reference only that library directory; never load the live site's includes.
    lua = ''
    if 'lua' in version.lower():
        library = Path(executable).resolve().parent.parent / 'lib/lua'
        if not (library / 'resty/core.lua').is_file():
            library = Path('/www/server/nginx/lib/lua')
        if (library / 'resty/core.lua').is_file():
            lua = 'lua_package_path ' + json.dumps(str(library / '?.lua') + ';;') + ';\n'
    with socket.socket() as reserve:
        reserve.bind(('127.0.0.1', 0))
        port = reserve.getsockname()[1]
    with tempfile.TemporaryDirectory(prefix='hanyi-checkout-test-') as temporary:
        directory = Path(temporary)
        (directory / 'logs').mkdir()
        config = directory / 'nginx.conf'
        access = directory / 'access.log'
        config.write_text('error_log stderr error;\npid ' + str(directory / 'nginx.pid') + ';\n'
                          'events {}\nhttp { ' + lua + 'access_log ' + str(access) + ';\nserver { listen 127.0.0.1:' + str(port) + ';\n'
                          + block + '\nlocation / { return 404; }\n}}\n', encoding='utf-8')
        command = [executable, '-p', temporary + '/', '-c', str(config)]
        subprocess.run(command + ['-t'], check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        child = subprocess.Popen(command + ['-g', 'daemon off; master_process off;'], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        try:
            for _ in range(60):
                try:
                    with socket.create_connection(('127.0.0.1', port), timeout=.2):
                        break
                except OSError:
                    if child.poll() is not None:
                        raise RuntimeError(child.stderr.read().decode())
                    time.sleep(.05)
            def request(method, target):
                connection = http.client.HTTPConnection('127.0.0.1', port, timeout=3)
                try:
                    connection.request(method, target)
                    response = connection.getresponse()
                    result = response.status, dict(response.getheaders())
                    response.read()
                    return result
                finally:
                    connection.close()
            query = '?client_sn=SQ' + 'a' * 30 + '&total_amount=100&subject=%E7%BF%B0%20%26%20A%2BB&return_url=https%3A%2F%2Fwww.hanyipaimai.com%2Fpayment-return.html%3ForderId%3D941&sign=' + 'A' * 32
            for method in ['GET', 'HEAD']:
                status, headers = request(method, '/payment-checkout.html' + query)
                assert status == 302
                assert headers['Location'] == 'https://qr.shouqianba.com/gateway' + query
                assert headers['Cache-Control'] == 'no-store'
                assert headers['Referrer-Policy'] == 'no-referrer'
            assert request('GET', '/payment-checkout.html')[0] == 400
            assert request('POST', '/payment-checkout.html' + query)[0] == 405
            status, headers = request('GET', '/payment-checkout.html?url=https://attacker.invalid/&next=//attacker.invalid')
            assert status == 302 and headers['Location'].startswith('https://qr.shouqianba.com/gateway?')
        finally:
            child.terminate()
            try:
                child.communicate(timeout=5)
            except subprocess.TimeoutExpired:
                child.kill()
                child.communicate()
        assert not access.exists() or not access.read_text().strip(), 'Signed query must not appear in access logs'
    print(json.dumps({'passed': True, 'checks': ['GET/HEAD 302', 'raw query preserved', 'fixed provider host', 'no-store/no-referrer', 'empty request 400', 'POST 405', 'no signed query access log'], 'productionConfigChanged': False, 'providerRequests': 0}))


if __name__ == '__main__':
    main()
