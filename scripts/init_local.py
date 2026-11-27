"""Prepare a dedicated empty hanyi_local database using the delivery schema."""
import base64
import getpass
import json
import os
from pathlib import Path
import secrets
import shutil
import subprocess
import sys
import tempfile


def private_file(path):
    return open(path, 'x', encoding='utf-8', opener=lambda name, flags: os.open(name, flags, 0o600))


def initialize(root, local, args):
    local.mkdir(parents=True, exist_ok=True, mode=0o700)
    destination = local / 'environment.json'
    if destination.exists():
        raise RuntimeError('Local configuration already exists; use start.')
    client = shutil.which('mysql')
    if not client:
        raise RuntimeError('Install the MySQL 8 client and add mysql to PATH.')
    password = os.environ.get('HANYI_LOCAL_DB_PASSWORD')
    if password is None:
        password = getpass.getpass(f'MySQL password for local account {args.db_user}: ')
    if not args.db_user or any(c in args.db_user + password for c in '\r\n\x00'):
        raise RuntimeError('Invalid MySQL login details.')
    config = {
        'SPRING_PROFILES_ACTIVE': 'prod,druid', 'SERVER_PORT': '38081',
        'DB_URL': f'jdbc:mysql://127.0.0.1:{args.mysql_port}/hanyi_local?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true',
        'DB_USERNAME': args.db_user, 'DB_PASSWORD': password,
        'REDIS_HOST': '127.0.0.1', 'REDIS_PORT': str(args.redis_port), 'REDIS_DATABASE': '13',
        'REDIS_PASSWORD': os.environ.get('HANYI_LOCAL_REDIS_PASSWORD', ''),
        'RUOYI_TOKEN_SECRET': secrets.token_urlsafe(48), 'AUCTION_DATA_KEY': secrets.token_urlsafe(32),
        'LIVE_IDENTITY_ENCRYPTION_KEY': base64.b64encode(secrets.token_bytes(32)).decode(),
        'RUOYI_UPLOAD_PATH': str(local / 'uploads'), 'LIVE_ENABLED': 'true', 'LIVE_MEDIA_READY': 'false',
        'LIVE_ALLOWED_ORIGINS': 'http://127.0.0.1:5188,http://localhost:5188',
        'LIVE_TRTC_APP_ID': '0', 'LIVE_TRTC_SDK_SECRET': '', 'LIVE_TRTC_SECRET_ID': '', 'LIVE_TRTC_SECRET_KEY': '',
        'SQB_ENABLED': 'false', 'PAYPAL_ENABLED': 'false', 'ALIPAY_ENABLED': 'false',
        'ACCOUNT_SMS_ENABLED': 'false', 'GOODS_TRANSLATION_ENABLED': 'false',
        'SWAGGER_ENABLED': 'false', 'DRUID_CONSOLE_ENABLED': 'false',
        'LOCAL_FFMPEG': shutil.which('ffmpeg') or 'ffmpeg',
    }
    # The schema initializer checks for existing tables before doing any writes.
    # Stage the configuration first so simultaneous init requests cannot race.
    staging = local / 'environment.initializing'
    output = private_file(staging)
    try:
        with output:
            json.dump(config, output, ensure_ascii=False, indent=2)
        if destination.exists():
            raise RuntimeError('Local configuration already exists; use start.')
        with tempfile.TemporaryDirectory(prefix='hanyi-local-') as folder:
            options = Path(folder) / 'mysql.cnf'
            # Quote credentials according to the MySQL option file syntax.
            quote = lambda value: '"' + value.replace('\\', '\\\\').replace('"', '\\"') + '"'
            with private_file(options) as output:
                output.write(f'[client]\nprotocol=tcp\nhost=127.0.0.1\nport={args.mysql_port}\nuser={quote(args.db_user)}\npassword={quote(password)}\n')
            command = [sys.executable, str(root / 'deploy/init-database.py'), '--mysql', client,
                       '--database', 'hanyi_local', '--defaults-file', str(options)]
            if os.environ.get('HANYI_LOCAL_ADMIN_PASSWORD'):
                command.extend(['--admin-password-env', 'HANYI_LOCAL_ADMIN_PASSWORD'])
            env = dict(os.environ, MYSQL_TEST_LOGIN_FILE=str(Path(folder) / 'unused-login-file'))
            subprocess.run(command, cwd=root, env=env, check=True)
        staging.replace(destination)
    except BaseException:
        staging.unlink(missing_ok=True)
        raise
    print('Local configuration ready. Start with start-local.cmd.')
