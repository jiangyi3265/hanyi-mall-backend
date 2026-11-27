#!/usr/bin/env python3
"""Preview or install the six phase-three gifts via the MySQL CLI and upload directory."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

KEYS = ('firecrackers', 'party-popper', 'golden-peony', 'birthday-cake', 'tiny-heart', 'lollipop')
RELATIVE = Path('upload/gifts/phase3-final')


def media_path(bundle, item):
    name = item['file']
    if not re.fullmatch(r'[a-z-]+-[0-9a-f]{14}\.(png|webp)', name):
        raise ValueError('Unexpected gift asset name: ' + name)
    asset = bundle / name
    verify_file(asset, item)
    return asset


def verify_file(path, item):
    if path.stat().st_size != item['bytes'] or hashlib.sha256(path.read_bytes()).hexdigest() != item['sha256']:
        raise ValueError('Invalid asset digest: ' + str(path))


def install(source, directory, item):
    directory.mkdir(parents=True, exist_ok=True)
    path = directory / source.name
    if not path.exists():
        fd, tmp = tempfile.mkstemp(dir=str(directory))
        try:
            with os.fdopen(fd, 'wb') as out, source.open('rb') as inp:
                shutil.copyfileobj(inp, out)
            os.chmod(tmp, 0o644)
            try:
                os.link(tmp, path)
            except FileExistsError:
                pass
        finally:
            os.unlink(tmp)
    verify_file(path, item)


def db_text(value):
    # Encoding literals as UTF-8 bytes also works with NO_BACKSLASH_ESCAPES.
    return "CONVERT(X'" + value.encode('utf-8').hex() + "' USING utf8mb4)"


def sql_for(rows, apply):
    values = []
    for index, row in enumerate(rows):
        light = row['key'] in ('tiny-heart', 'lollipop')
        image = '/profile/' + (RELATIVE / row['image']['file']).as_posix()
        animation = '' if light else '/profile/' + (RELATIVE / row['animation']['file']).as_posix()
        sort_order = index - 3 if light else index + 71
        fields = [db_text(v) for v in (row['key'], row['name'], row['name_en'], image, animation)]
        values.append('(' + ','.join(fields + [str(int(light)), str(sort_order)]) + ')')
    setup = """
SET NAMES utf8mb4;
CREATE TEMPORARY TABLE gift_stage(
 slug VARCHAR(32) PRIMARY KEY, cn VARCHAR(80), en VARCHAR(120), image VARCHAR(255), animation VARCHAR(255),
 light TINYINT, sort_order INT, gift_id BIGINT NULL, decision VARCHAR(24)
);
INSERT INTO gift_stage(slug,cn,en,image,animation,light,sort_order) VALUES """ + ',\n'.join(values) + ';\n'
    if apply:
        setup += """
SET @gift_lock=CONCAT('phase3-gifts:',LEFT(SHA2(DATABASE(),256),40));
CREATE TEMPORARY TABLE gift_lock_check(id INT PRIMARY KEY);
INSERT INTO gift_lock_check VALUES(1);
INSERT INTO gift_lock_check SELECT 1 WHERE COALESCE(GET_LOCK(@gift_lock,20),0)<>1;
"""
    setup += """
START TRANSACTION;
CREATE TEMPORARY TABLE gift_match AS
 SELECT s.slug,COUNT(p.id) AS seen,
 SUM(IF(p.id IS NOT NULL AND COALESCE(x.archived,0)=0,1,0)) AS active,
 MIN(IF(COALESCE(x.archived,0)=0,p.id,NULL)) AS active_id
 FROM gift_stage s LEFT JOIN live_product p ON p.kind='gift' AND p.room_id IS NULL AND
 (BINARY p.name IN (s.cn,CONCAT('L',p.priority,' ',s.cn),CONCAT('L',p.priority,s.cn)) OR BINARY p.image=s.image)
 LEFT JOIN live_product_extra x ON x.product_id=p.id GROUP BY s.slug;
UPDATE gift_stage s JOIN gift_match m ON m.slug=s.slug SET s.gift_id=IF(m.active=1,m.active_id,NULL),
 s.decision=CASE WHEN m.active>1 THEN 'skip-ambiguous' WHEN m.active=1 THEN 'update-media'
 WHEN m.seen>0 THEN 'skip-archived' WHEN s.light=1 THEN 'new-public' ELSE 'new-draft' END;
UPDATE gift_stage s JOIN live_product p ON p.id=s.gift_id LEFT JOIN live_product_extra x ON x.product_id=p.id
 SET s.decision='current' WHERE BINARY p.image=s.image AND BINARY COALESCE(x.animation_url,'')=s.animation
 AND (s.light=0 OR (p.effect='chat_only' AND p.priority=1 AND p.price=0.10 AND p.broadcast=0 AND p.enabled=1 AND p.points=0.10));
"""
    if not apply:
        return setup + """
SELECT s.slug,s.cn,s.decision,p.id,p.price,p.enabled FROM gift_stage s
 LEFT JOIN live_product p ON p.id=s.gift_id ORDER BY s.sort_order;
ROLLBACK;
"""
    return setup + """
INSERT INTO live_product(kind,name,name_en,price,priority,duration_seconds,image,effect,effect_seconds,points,
 ranked,broadcast,enabled,room_id,sort_order)
 SELECT 'gift',cn,en,IF(light=1,0.10,0.01),1,60,image,IF(light=1,'chat_only','popup'),
 IF(light=1,1,6),IF(light=1,0.10,0),1,0,light,NULL,sort_order FROM gift_stage
 WHERE decision IN ('new-public','new-draft');
UPDATE gift_stage s JOIN live_product p ON p.kind='gift' AND p.room_id IS NULL AND BINARY p.name=s.cn AND BINARY p.image=s.image
 SET s.gift_id=p.id WHERE s.decision IN ('new-public','new-draft');
UPDATE live_product p JOIN gift_stage s ON s.gift_id=p.id AND s.decision='update-media' AND s.light=0
 SET p.image=s.image;
UPDATE live_product p JOIN gift_stage s ON s.gift_id=p.id AND s.decision='update-media' AND s.light=1
 SET p.image=s.image,p.price=0.10,p.priority=1,p.points=0.10,p.effect='chat_only',p.broadcast=0,p.enabled=1;
INSERT INTO live_product_extra(product_id,animation_url)
 SELECT gift_id,animation FROM gift_stage WHERE decision IN ('update-media','new-public','new-draft')
 ON DUPLICATE KEY UPDATE animation_url=VALUES(animation_url);
INSERT INTO live_audit(room_id,actor,action,subject_id,detail)
 SELECT 0,'phase3-release','save_product',gift_id,JSON_OBJECT('name',cn,'decision',decision)
 FROM gift_stage WHERE decision IN ('update-media','new-public','new-draft');
COMMIT;
SELECT RELEASE_LOCK(@gift_lock);
SELECT s.slug,s.cn,s.decision,p.id,p.price,p.enabled,p.effect FROM gift_stage s
 LEFT JOIN live_product p ON p.id=s.gift_id ORDER BY s.sort_order;
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--bundle', type=Path, default=Path(__file__).resolve().parent / 'media/phase3-final-gifts')
    parser.add_argument('--upload-root', type=Path, help='RUOYI_UPLOAD_PATH. Required to install media.')
    parser.add_argument('--mysql', default='mysql')
    parser.add_argument('--defaults-extra-file', type=Path, help='Optional existing protected MySQL client file')
    parser.add_argument('--database', help='Name of the application database')
    parser.add_argument('--apply', action='store_true', help='Install assets then commit catalogue changes; default is preview')
    parser.add_argument('--sql-out', type=Path, help='Write SQL instead of running the mysql client')
    args = parser.parse_args()
    if not args.sql_out and not re.fullmatch(r'[A-Za-z0-9_]{1,64}', args.database or ''):
        parser.error('Set --database to the application database name')
    if args.apply and (not args.upload_root or not args.upload_root.is_dir()):
        parser.error('--apply requires the existing --upload-root directory')
    rows = json.loads((args.bundle / 'catalog.json').read_text(encoding='utf-8'))
    if [r['key'] for r in rows] != list(KEYS):
        raise ValueError('Gift manifest is incomplete or reordered')
    assets = [(media_path(args.bundle, item), item) for row in rows
              for item in [row['image'], row['animation']] if item]
    if args.apply:
        for source, item in assets:
            install(source, args.upload_root / RELATIVE, item)
    sql = sql_for(rows, args.apply)
    if args.sql_out:
        args.sql_out.write_text(sql, encoding='utf-8')
        return
    command = [args.mysql]
    client_dir = None
    if args.defaults_extra_file:
        client_file = args.defaults_extra_file.resolve(strict=True)
        client_dir = client_file.parent
        command.append('--defaults-extra-file=./' + client_file.name)
    command += ['--default-character-set=utf8mb4', '--batch', args.database]
    subprocess.run(command, cwd=client_dir, input=sql.encode('utf-8'), check=True)


if __name__ == '__main__':
    main()
