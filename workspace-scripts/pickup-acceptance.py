"""Exercise pickup codes on disposable MySQL, Redis and real browser screens."""
from acceptance import Acceptance, ROOT, executable
import sys

qa = Acceptance(ROOT / 'tmp' / (sys.argv[1] if len(sys.argv)>1 else 'pickup-nov10'))
try:
    qa.start()
    qa.sql('pickup-migration-repeat', (ROOT/'RuoYi-Vue/sql/qicai_pickup_code_upgrade_20261110.sql').read_text(encoding='utf8'), 'qicai_acceptance')
    import bcrypt
    hashed = bcrypt.hashpw(qa.env['QICAI_ADMIN_PASSWORD'].encode(), bcrypt.gensalt()).decode()
    qa.sql('pickup-customers', f"INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status) VALUES('consumer','13810101110','{hashed}','提货客户','测试地址','ACTIVE'),('business','13810101111','{hashed}','企业客户','企业地址','ACTIVE');", 'qicai_acceptance')
    qa.env['QICAI_PLAYWRIGHT_DIR'] = str(ROOT / 'tmp/qa-tools/node_modules/playwright')
    qa.run('fulfillment-api-browser', [executable('node'), 'scripts/fulfillment-api-browser.cjs'])
    try:
        qa.run('pickup-api-browser', [executable('node'), 'scripts/pickup-api-browser.cjs'])
    finally:
        qa.run('pickup-integration', [executable('mvn.cmd'), '-o', '-B', '-pl', 'ruoyi-admin', '-am', 'test-compile', 'org.apache.maven.plugins:maven-failsafe-plugin:2.22.2:integration-test', 'org.apache.maven.plugins:maven-failsafe-plugin:2.22.2:verify', '-Dit.test=QicaiPickupCodeIT', '-DfailIfNoTests=false'], ROOT / 'RuoYi-Vue')
finally:
    qa.stop()
