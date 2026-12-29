"""Focused November fulfillment checks, using a freshly initialized disposable DB."""
from acceptance import Acceptance, ROOT, executable
from pathlib import Path
import sys, os

qa = Acceptance(ROOT / 'tmp' / (sys.argv[1] if len(sys.argv)>1 else 'fulfillment-nov10'))
try:
    qa.start()
    qa.sql('fulfillment-migration-repeat', (ROOT/'RuoYi-Vue/sql/qicai_fulfillment_upgrade_20261110.sql').read_text(encoding='utf8'), 'qicai_acceptance')
    import bcrypt
    hashed = bcrypt.hashpw(qa.env['QICAI_ADMIN_PASSWORD'].encode(), bcrypt.gensalt()).decode()
    qa.sql('fulfillment-customers', f"INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status) VALUES('consumer','13810101110','{hashed}','分仓客户','测试地址','ACTIVE'),('business','13810101111','{hashed}','企业客户','企业地址','ACTIVE');", 'qicai_acceptance')
    qa.env['QICAI_PLAYWRIGHT_DIR'] = str(ROOT / 'tmp/qa-tools/node_modules/playwright')
    try:
        qa.run('fulfillment-api-browser', [executable('node'), 'scripts/fulfillment-api-browser.cjs'])
    finally:
        qa.run('fulfillment-retention-integration', [executable('mvn.cmd'), '-o', '-B', '-pl', 'ruoyi-admin', '-am', 'test-compile', 'org.apache.maven.plugins:maven-failsafe-plugin:2.22.2:integration-test', 'org.apache.maven.plugins:maven-failsafe-plugin:2.22.2:verify', '-Dit.test=QicaiDeliveryRetentionIT', '-DfailIfNoTests=false'], ROOT / 'RuoYi-Vue')
finally:
    qa.stop()
