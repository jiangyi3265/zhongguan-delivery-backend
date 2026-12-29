"""Dispatch/export acceptance on disposable local services only."""
from acceptance import Acceptance, ROOT, executable
import sys, json, zipfile, xml.etree.ElementTree as ET
qa=Acceptance(ROOT/'tmp'/(sys.argv[1] if len(sys.argv)>1 else 'dispatch-nov10'))
try:
    qa.start()
    qa.sql('dispatch-migration-repeat',(ROOT/'RuoYi-Vue/sql/qicai_dispatch_upgrade_20261110.sql').read_text(encoding='utf8'),'qicai_acceptance')
    import bcrypt
    hashed=bcrypt.hashpw(qa.env['QICAI_ADMIN_PASSWORD'].encode(),bcrypt.gensalt()).decode()
    qa.sql('dispatch-customers',f"INSERT INTO qc_customer(audience,phone,password_hash,contact_name,address,status) VALUES('consumer','13810101110','{hashed}','提货客户','测试地址','ACTIVE'),('business','13810101111','{hashed}','企业客户','企业地址','ACTIVE');",'qicai_acceptance')
    qa.env['QICAI_PLAYWRIGHT_DIR']=str(ROOT/'tmp/qa-tools/node_modules/playwright')
    qa.run('fulfillment-api-browser',[executable('node'),'scripts/fulfillment-api-browser.cjs'])
    qa.run('dispatch-api-browser',[executable('node'),'scripts/dispatch-api-browser.cjs'])
    out=ROOT/'tmp'/(sys.argv[1] if len(sys.argv)>1 else 'dispatch-nov10')
    expected=json.loads((out/'export-expected.json').read_text('utf8'))
    ns={'s':'http://schemas.openxmlformats.org/spreadsheetml/2006/main'}
    with zipfile.ZipFile(out/'warehouse-orders.xlsx') as z:
        strings=[''.join(n.itertext()) for n in ET.fromstring(z.read('xl/sharedStrings.xml')).findall('s:si',ns)]
        sheet=ET.fromstring(z.read('xl/worksheets/sheet1.xml'))
        rows=sheet.findall('s:sheetData/s:row',ns)
        assert len(rows)==expected['total']+1 and len(rows)>21, (len(rows),expected)
        assert len(ET.fromstring(z.read('xl/worksheets/sheet2.xml')).findall('s:sheetData/s:row',ns))==expected['total']+1
        assert not sheet.findall('.//s:f',ns), 'User input must never be a formula'
        for row in rows[1:]:
            cells={c.attrib['r'].rstrip('0123456789'):c for c in row}
            assert strings[int(cells['B'].find('s:v',ns).text)]==expected['warehouse']
            assert cells['E'].attrib.get('t')=='s' and cells['F'].attrib.get('t')=='s'
        assert '=2+2' in strings and expected['code'] in strings
    with zipfile.ZipFile(out/'filtered-orders.xlsx') as z:
        assert len(ET.fromstring(z.read('xl/worksheets/sheet1.xml')).findall('s:sheetData/s:row',ns))==2
    qa.sql('dispatch-invariants',"SELECT COUNT(*) AS duplicate_active_orders FROM (SELECT order_id FROM qc_delivery_task WHERE deleted=0 GROUP BY order_id HAVING COUNT(*)>1) t; SELECT action,COUNT(*) FROM qc_business_audit WHERE action IN('WITHDRAW_DELIVERY','DELETE_DELIVERY','CHANGE_DISPATCH_DESTINATION') GROUP BY action;",'qicai_acceptance')
    print('PASS XLSX: all filtered orders across pages; separate items; numeric amounts; text phone/code/formula-like names')
finally:
    qa.stop()
