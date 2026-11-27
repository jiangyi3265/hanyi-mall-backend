#!/usr/bin/env python3
"""Initialize an existing EMPTY MySQL 8 database; never upgrade a running store."""
import argparse
import getpass
import os
from pathlib import Path
import re
import subprocess
import sys

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--mysql', default='mysql')
    options = parser.add_mutually_exclusive_group(required=True)
    options.add_argument('--defaults-extra-file', type=Path)
    options.add_argument('--defaults-file', type=Path, help='Use this client configuration alone')
    parser.add_argument('--database', required=True)
    parser.add_argument('--admin-password-env', help='Optional CI environment variable NAME, not the password')
    args = parser.parse_args()
    if not re.fullmatch(r'[A-Za-z][A-Za-z0-9_]{0,63}', args.database):
        parser.error('Invalid database name')
    config = (args.defaults_file or args.defaults_extra_file).resolve(strict=True)
    if os.name != 'nt' and config.stat().st_mode & 0o077:
        parser.error('MySQL client configuration must have permissions 0600')
    option = '--defaults-file=' if args.defaults_file else '--defaults-extra-file='
    command = [args.mysql, option + str(config), '--default-character-set=utf8mb4', '--batch', '--skip-column-names', args.database]
    def sql(text):
        result = subprocess.run(command, input=text.encode('utf-8'), stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        if result.returncode:
            # Never echo SQL or credentials into logs.
            if b'ERROR 1419' in result.stderr:
                raise RuntimeError('MySQL binary logging prevents this account from creating triggers. Check the server trigger privileges; schema setup may be incomplete.')
            raise RuntimeError('MySQL operation failed. Check connection, permissions and server log.')
        return result.stdout.decode('utf-8').strip()
    count = sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE();")
    if count != '0':
        raise RuntimeError('Refusing to initialize: database is not empty. Restore/upgrade separately.')
    password = os.environ.get(args.admin_password_env, '') if args.admin_password_env else getpass.getpass('New admin password (12-20 characters): ')
    if len(password) < 12 or len(password.encode('utf-16-le')) // 2 > 20 or len(password.encode('utf-8')) > 72:
        raise RuntimeError('Admin password must be 12-20 characters, matching the existing admin login limit.')
    if not args.admin_password_env and password != getpass.getpass('Confirm admin password: '):
        raise RuntimeError('Passwords do not match.')
    import bcrypt
    password_hash = bcrypt.hashpw(password.encode('utf-8'), bcrypt.gensalt(rounds=12, prefix=b'2a')).decode('ascii')
    folder = Path(__file__).resolve().parent / 'database'
    schema = (folder / 'schema.sql').read_text(encoding='utf-8')
    bootstrap = (folder / 'bootstrap.sql').read_text(encoding='utf-8').replace('__ADMIN_BCRYPT__', password_hash)
    # MySQL DDL commits implicitly. If setup fails, examine this NEW database before retrying.
    sql(schema)
    sql('START TRANSACTION;\n' + bootstrap + '\nCOMMIT;')
    migrations = sorted((folder / 'migrations').glob('*.sql'))
    # The backfill name sorts before its prerequisite, which adds live_event.bid_id.
    backfill = folder / 'migrations' / '20261108-live-bid-event-backfill.sql'
    prerequisite = folder / 'migrations' / '20261108-live-bid-events.sql'
    if backfill in migrations and prerequisite in migrations:
        migrations.remove(backfill)
        migrations.insert(migrations.index(prerequisite) + 1, backfill)
    for migration in migrations:
        try:
            sql(migration.read_text(encoding='utf-8'))
        except RuntimeError as exc:
            raise RuntimeError('Migration failed: ' + migration.name + '. ' + str(exc)) from exc
    print('Initialized ' + args.database + '. Admin username: admin. No demo orders or payment credentials were installed.')

if __name__ == '__main__':
    try:
        main()
    except (RuntimeError, OSError, ImportError) as exc:
        sys.exit(str(exc))
