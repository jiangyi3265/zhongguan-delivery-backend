"""Member-price upgrade against isolated services, never production data."""
from acceptance import Acceptance, ROOT, executable
import sys, bcrypt
qa=Acceptance(ROOT/'tmp'/(sys.argv[1] if len(sys.argv)>1 else 'member-price-qa'))
try:
    qa.start()
    qa.sql('member-price-repeat',(ROOT/'RuoYi-Vue/sql/qicai_member_price_upgrade_20261121.sql').read_text(encoding='utf8'),'qicai_acceptance')
    hashed=bcrypt.hashpw(qa.env['QICAI_ADMIN_PASSWORD'].encode(),bcrypt.gensalt()).decode()
    qa.sql('operations-customers',f"INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status) VALUES('consumer','13810101110','{hashed}','提货客户','测试地址','ACTIVE'),('business','13810101111','{hashed}','企业客户','企业地址','ACTIVE'),('consumer','13810101112','{hashed}','另一客户','另一地址','ACTIVE'); INSERT INTO qc_customer(audience,auth_method,status) VALUES('consumer','WECHAT','ACTIVE');",'qicai_acceptance')
    qa.env['QICAI_PLAYWRIGHT_DIR']=str(ROOT/'tmp/qa-tools/node_modules/playwright')
    qa.run('fulfillment-api-browser',[executable('node'),'scripts/fulfillment-api-browser.cjs'])
    qa.run('operations-api-browser',[executable('node'),'scripts/operations-api-browser.cjs'])
    qa.run('member-price-api-browser',[executable('node'),'scripts/member-price-api-browser.cjs'])
    qa.run('operations-mysql-tests',[executable('mvn.cmd'),'-o','-B','-pl','ruoyi-admin','-am','-Dtest=QicaiOperationsIT','-Dsurefire.failIfNoSpecifiedTests=false','test'],ROOT/'RuoYi-Vue')
finally:
    qa.stop()
