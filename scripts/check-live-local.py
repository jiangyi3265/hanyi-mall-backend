#!/usr/bin/env python3
"""Run the live business integration checks ONLY on the isolated loopback test database.
Build the backend first. Prepare hanyi_live_test on 127.0.0.1:33628 using the clean
schema/bootstrap and live migration, with test-only root/empty password. Stop its
backend scheduler before running. This runner makes no cloud/payment API calls.
"""
import argparse
import io
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import zipfile

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', default='java')
    parser.add_argument('--only', help='Run one isolated check class (com.ruoyi.auction.*Checks only)')
    args = parser.parse_args()
    # The isolated withdrawal checks encrypt synthetic bank details with a local fixture key.
    os.environ['AUCTION_DATA_KEY'] = secrets.token_urlsafe(32)
    root = Path(__file__).resolve().parents[1]
    jar = root / 'ruoyi-admin/target/ruoyi-admin.jar'
    with tempfile.TemporaryDirectory(prefix='hanyi-live-check-') as folder:
        libs = Path(folder)
        with zipfile.ZipFile(jar) as archive:
            # Tests load loose classes, whereas deployment loads the nested JARs.
            # Fail rather than testing new classes against a stale deployment artifact.
            checked = 0
            for module in ['ruoyi-admin', 'ruoyi-system', 'ruoyi-common', 'ruoyi-framework']:
                classes = root / module / 'target/classes'
                nested = None
                if module != 'ruoyi-admin':
                    matches = [n for n in archive.namelist() if n.startswith('BOOT-INF/lib/' + module + '-') and n.endswith('.jar')]
                    if len(matches) != 1:
                        raise RuntimeError('Missing or ambiguous packaged module: ' + module)
                    nested = zipfile.ZipFile(io.BytesIO(archive.read(matches[0])))
                try:
                    for path in classes.rglob('*.class'):
                        name = path.relative_to(classes).as_posix()
                        packed = nested.read(name) if nested else archive.read('BOOT-INF/classes/' + name)
                        if path.read_bytes() != packed:
                            raise RuntimeError('Stale deployment class; rebuild package: ' + module + '/' + name)
                        checked += 1
                finally:
                    if nested:
                        nested.close()
            print(f'PASS: {checked} compiled classes match the deployable backend package', flush=True)
            for item in archive.infolist():
                if item.filename.startswith('BOOT-INF/lib/') and item.filename.endswith('.jar'):
                    (libs / Path(item.filename).name).write_bytes(archive.read(item))
        cp = os.pathsep.join(str(root / path) for path in [
            'ruoyi-system/target/test-classes',
            'ruoyi-system/target/classes',
            'ruoyi-common/target/classes']) + os.pathsep + str(libs / '*')
        if args.only:
            import re
            if not re.fullmatch(r'com\.ruoyi\.auction\.(?:live|service)\.[A-Za-z]+Checks', args.only):
                raise ValueError('Invalid isolated check class')
            return subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8', '-cp', cp, args.only,
                'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai']).returncode
        raw_body = subprocess.run([args.java, '-Dfile.encoding=UTF-8', '-cp', cp,
            'com.ruoyi.auction.live.LiveCallbackBodyChecks'])
        if raw_body.returncode:
            return raw_body.returncode
        protocol = subprocess.run([args.java, '-Dfile.encoding=UTF-8', '-cp', cp,
            'com.ruoyi.auction.service.ShouqianbaRefundChecks'])
        if protocol.returncode:
            return protocol.returncode
        configuration = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.live.CommerceFeatureConfigChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai'])
        if configuration.returncode:
            return configuration.returncode
        presentation = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.live.LivePresentationChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai'])
        if presentation.returncode:
            return presentation.returncode
        result = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.live.LiveFlowChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai'])
        if result.returncode:
            return result.returncode
        result = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.live.LiveRecordsChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai'])
        if result.returncode:
            return result.returncode
        result = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.live.LiveQueueChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai'])
        if result.returncode:
            return result.returncode
        result = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.live.LiveCatalogueChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai'])
        if result.returncode:
            return result.returncode
        result = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
            '-cp', cp, 'com.ruoyi.auction.service.PhoneVerificationChecks',
            'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai']).returncode
        if result:
            return result
        for check in ['com.ruoyi.auction.live.LiveDirectoryChecks', 'com.ruoyi.auction.live.LiveOfficialRoomChecks', 'com.ruoyi.auction.live.ShopFundsChecks', 'com.ruoyi.auction.live.ProductDistributionChecks', 'com.ruoyi.auction.live.LiveShopChecks', 'com.ruoyi.auction.live.LiveShopShelfChecks', 'com.ruoyi.auction.live.LiveAppraisalTimingChecks', 'com.ruoyi.auction.live.LiveCallsReportsChecks', 'com.ruoyi.auction.live.LiveAppraisalExchangeChecks', 'com.ruoyi.auction.live.LiveRoomDecorationChecks', 'com.ruoyi.auction.live.LiveExtensionsChecks', 'com.ruoyi.auction.live.LiveProxyDelayChecks', 'com.ruoyi.auction.live.LiveBidEventChecks', 'com.ruoyi.auction.service.LiveDisplayRateChecks', 'com.ruoyi.auction.live.LivePushChecks', 'com.ruoyi.auction.live.CreditBonusChecks', 'com.ruoyi.auction.live.LiveGiftWalletChecks', 'com.ruoyi.auction.live.LiveGiftBagChecks', 'com.ruoyi.auction.live.PayPalCreditChecks', 'com.ruoyi.auction.live.CreditOrderRefundChecks', 'com.ruoyi.auction.live.RechargeReconciliationChecks']:
            result = subprocess.run([args.java, '-Duser.timezone=Asia/Shanghai', '-Dfile.encoding=UTF-8',
                '-cp', cp, check,
                'jdbc:mysql://127.0.0.1:33628/hanyi_live_test?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=Asia/Shanghai']).returncode
            if result:
                return result
        return 0

if __name__ == '__main__':
    raise SystemExit(main())
