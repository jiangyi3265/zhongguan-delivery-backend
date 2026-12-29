"""Local disposable MySQL/Redis + HTTP and simulated WeChat payments only."""
from acceptance import Acceptance, ROOT, executable
from datetime import datetime
qa = Acceptance(ROOT/'tmp'/'group-buy-1217'/datetime.now().strftime('run-%Y%m%d%H%M%S'))
try:
    qa.run('jar',[executable('mvn.cmd'),'-o','-B','-pl','ruoyi-admin','-am','package','-DskipTests=false'],ROOT/'RuoYi-Vue')
    qa.start()
    qa.sql('group-repeat',(ROOT/'RuoYi-Vue/sql/qicai_group_buy_upgrade_20261217.sql').read_text(encoding='utf8'),'qicai_acceptance')
    qa.env.update(SPRING_REDIS_HOST='127.0.0.1',SPRING_REDIS_PORT='16399')
    qa.run('group-payments',[executable('mvn.cmd'),'-B','-pl','ruoyi-admin','-am','test-compile',
            'org.apache.maven.plugins:maven-failsafe-plugin:2.22.2:integration-test','org.apache.maven.plugins:maven-failsafe-plugin:2.22.2:verify',
            '-Dit.test=WechatPaymentIT#cart*+group*','-DfailIfNoTests=false','-Dfailsafe.failIfNoSpecifiedTests=false','-DargLine=-Xmx512m -XX:ActiveProcessorCount=2 -XX:HeapBaseMinAddress=8g','-Druoyi.profile='+str(qa.runtime/'uploads')],ROOT/'RuoYi-Vue')
    import xml.etree.ElementTree as ET
    results=ET.parse(ROOT/'RuoYi-Vue/ruoyi-admin/target/failsafe-reports/TEST-com.ruoyi.qicai.payment.WechatPaymentIT.xml').getroot()
    assert int(results.attrib['tests'])>=15 and all(results.attrib[k]=='0' for k in ('failures','errors','skipped'))
    names={case.attrib['name'] for case in results.findall('testcase')}
    assert {'cartBusinessHasOwnPricesAndAddress','cartOneOrderOnePaymentAndRefund','cartRejectsStaleStockPriceMixedAndMalformedRequestsAtomically',
            'groupSiteAndProductSelection','groupRejectsInvalidScope',
            'groupInvitationStaysWithOneWarehouse',
            'groupScheduledTwentyAtOneWarehouseFifteenAtAnother',
            'groupCutoffUsesProviderSecondsAndRetainsOneRefundNumber',
            'groupRefundAnomaliesAreVisibleAndNeverReleaseStockEarly',
            'groupSettlementRollsBackOneFailureThenRecoversWithoutDoubleRefund'} <= names
    print('Group-buy integration passed',flush=True)
finally:
    qa.stop()
