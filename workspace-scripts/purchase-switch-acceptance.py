"""Real service and browser checks for the global purchase switch, local fixtures only."""
from acceptance import Acceptance, ROOT, executable
import sys
qa=Acceptance(ROOT/'tmp'/(sys.argv[1] if len(sys.argv)>1 else 'purchase-switch-nov10'))
try:
    qa.start()
    import bcrypt
    hashed=bcrypt.hashpw(qa.env['QICAI_ADMIN_PASSWORD'].encode(),bcrypt.gensalt()).decode()
    qa.sql('purchase-customers',f"INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status) VALUES('consumer','13810101110','{hashed}','个人测试','测试地址','ACTIVE'),('business','13810101111','{hashed}','企业测试','企业地址','ACTIVE');",'qicai_acceptance')
    qa.env['QICAI_PLAYWRIGHT_DIR']=str(ROOT/'tmp/qa-tools/node_modules/playwright')
    qa.run('purchase-switch-api-browser',[executable('node'),'scripts/purchase-switch-api-browser.cjs'])
finally:
    qa.stop()
