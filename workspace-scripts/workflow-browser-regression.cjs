// Actual Chromium, built pages and live Spring HTTP/MySQL. Java supplies a synthetic payment provider.
const qa=require('./acceptance-context.cjs')(),{chromium}=require('./playwright-runtime.cjs')
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict')
const fixture=JSON.parse(fs.readFileSync(0,'utf8')),results=[],errors=[],network=[],externalPreloadRequests=[]
assert(Number.isInteger(fixture.apiPort)&&fixture.apiPort>1024)
let browser, releaseInitialRead, markInitialRead; let initialRead = true; const initialReadSeen = new Promise(resolve => { markInitialRead=resolve }); const initialReadRelease = new Promise(resolve => { releaseInitialRead=resolve })
function pass(name){results.push({name,passed:true})}
function monitor(page){
 const starts=new WeakMap();let lastNavigation=null
 page.on('pageerror',e=>errors.push(e.message));page.on('console',m=>{if(m.type()==='error')errors.push('console: '+m.text())})
 page.on('request',r=>{starts.set(r,Date.now());if(r.url()==='https://cdn.dcloud.net.cn/img/shadow-grey.png')externalPreloadRequests.push(r.url());if(r.isNavigationRequest()&&r.resourceType()==='document')lastNavigation={at:Date.now(),url:r.url()}})
 page.on('response',r=>{const u=new URL(r.url());if(u.pathname.includes('qicai'))network.push({path:u.pathname,status:r.status(),method:r.request().method()})})
 page.on('requestfailed',r=>{
  const event={url:r.url(),method:r.method(),resourceType:r.resourceType(),failure:r.failure()?.errorText,startedAt:starts.get(r),endedAt:Date.now(),page:page.url(),lastNavigation}
  // Navigating away triggers visibilitychange and Chromium can cancel that page's last
  // session heartbeat. All data requests and heartbeats outside document teardown still fail this test.
  if(event.failure==='net::ERR_ABORTED' && event.method==='GET' && event.resourceType==='xhr' &&
    new URL(event.url).pathname==='/prod-api/session/keepalive' && lastNavigation &&
    Math.abs(event.startedAt-lastNavigation.at)<100 && event.endedAt-lastNavigation.at<150) return
  errors.push(JSON.stringify(event))
 })
}
async function customer(page){await page.goto(process.env.QICAI_H5_URL+'/#/pages/auth/login?audience=consumer',{waitUntil:'networkidle'});if(await page.locator('.privacy-gate').isVisible()){
 await page.locator('.privacy-gate .privacy-check').click()
 await page.getByText('同意并继续',{exact:true}).click()
}
await page.locator('uni-input').filter({hasText:'请输入手机号'}).locator('input').fill(fixture.phone);await page.locator('uni-input').filter({hasText:'请输入密码'}).locator('input').fill('QcPayment2026!');await page.getByText('登录',{exact:true}).click();await page.locator('.mode.stock').waitFor();await page.waitForLoadState('networkidle')}
async function proofReadyBeforeReload(page){
 // Status text can render before its authenticated proof download finishes.
 // Verify the image has decoded before intentionally reloading the document;
 // retain all request-failure assertions so real failed downloads still fail.
 await page.locator('.proof-image').first().waitFor();
 await page.waitForFunction(()=>{const images=[...document.querySelectorAll('.proof-image img')];return images.length>0&&images.every(img=>img.complete&&img.naturalWidth>0)});
 assert.equal(await page.locator('.proof-error').count(),0);
 await page.waitForLoadState('networkidle');
}
;(async()=>{try{
 browser=await chromium.launch({headless:true,executablePath:process.env.QICAI_CHROME_BIN || undefined,args:['--no-proxy-server']})
 const context=await browser.newContext({viewport:{width:1440,height:960}})
 // Forward requests to the active isolated integration server; never fabricate a response.
 await context.route(/\/(prod-api\/|qicai\/)/,async route=>{const u=new URL(route.request().url());if(!(u.origin===new URL(process.env.QICAI_ADMIN_URL).origin&&u.pathname.startsWith('/prod-api/'))&&!(u.origin===new URL(process.env.QICAI_H5_URL).origin&&u.pathname.startsWith('/qicai/')))return route.continue();const response=await route.fetch({url:`http://127.0.0.1:${fixture.apiPort}${u.pathname.replace(/^\/prod-api/,'')}${u.search}`});if(initialRead&&u.pathname.endsWith('/refund')&&route.request().method()==='GET'){initialRead=false;markInitialRead();await initialReadRelease}await route.fulfill({response})})
 const admin=await context.newPage();monitor(admin)
 await admin.goto(process.env.QICAI_ADMIN_URL+'/login',{waitUntil:'networkidle'});await admin.getByPlaceholder('账号').fill('admin');await admin.getByPlaceholder('密码').fill(qa.password);const dashboardReady=admin.waitForResponse(r=>new URL(r.url()).pathname==='/prod-api/qicai/admin/dashboard');await admin.getByRole('button',{name:'登 录',exact:true}).click();await (await dashboardReady).finished();await admin.waitForURL(u=>!u.pathname.includes('/login'));await admin.waitForLoadState('networkidle')
 async function detail(){await admin.goto(process.env.QICAI_ADMIN_URL+'/qicai/orders',{waitUntil:'networkidle'});
  await admin.getByPlaceholder('搜索区县、仓点名称或地址').fill(fixture.warehouseName)
  await admin.locator('.districts .directory .entry').filter({hasText:'未分区'}).click()
  await admin.locator('.warehouse-folders .el-table__row').filter({hasText:fixture.warehouseName}).getByRole('button',{name:'查看仓内订单'}).click()
  await admin.getByPlaceholder('提货码、订单号、联系人或电话').fill(fixture.orderNo)
  await admin.getByRole('button',{name:'查询',exact:true}).click();const row=admin.locator('.el-table__body tr').filter({hasText:fixture.orderNo});await row.getByText('详情',{exact:true}).click();await admin.getByRole('heading',{name:'退款处理',exact:true}).waitFor()}
 await detail();await initialReadSeen;assert.equal(await admin.getByRole('button',{name:/申请全额退款 ¥/}).isDisabled(),true);assert(!network.some(r=>r.method==='POST'&&r.path.endsWith('/refund')));releaseInitialRead();await admin.locator('.refund-panel .el-loading-mask').waitFor({state:'hidden'});pass('initial-refund-read-blocks-mutation-and-cannot-overwrite-new-result');await admin.getByPlaceholder('简要说明退款原因（最多80字节，约26个汉字）').fill('隔离浏览器全额退款');await admin.getByRole('button',{name:/申请全额退款 ¥/}).click();await admin.getByText('等待审核',{exact:true}).waitFor();pass('admin-real-refund-request-persists-and-freezes-dispatch')
 await admin.locator('.refund-panel .el-loading-mask').waitFor({state:'hidden'});await admin.waitForLoadState('networkidle');await admin.reload({waitUntil:'networkidle'});await detail();await admin.getByText('等待审核',{exact:true}).waitFor();await admin.getByPlaceholder('说明同意或拒绝退款的依据').fill('隔离验收审核通过');await admin.getByRole('button',{name:'审核通过并申请微信退款',exact:true}).click();const otherLogin=await fetch(`http://127.0.0.1:${fixture.apiPort}/login`,{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({username:'admin',password:qa.password})});const otherSession=await otherLogin.json();assert(otherSession.token);await context.addCookies([{name:'Admin-Token',value:otherSession.token,url:process.env.QICAI_ADMIN_URL}]);await admin.locator('.el-message-box').getByRole('button',{name:'确定',exact:true}).click();await admin.getByText('登录会话已变化，请重新打开订单后操作',{exact:true}).waitFor();assert(!network.some(r=>r.method==='POST'&&r.path.endsWith('/refund/review')));pass('changed-admin-session-aborts-stale-refund-confirmation');await admin.reload({waitUntil:'networkidle'});await detail();await admin.locator('.refund-panel .el-loading-mask').waitFor({state:'hidden'});await admin.getByPlaceholder('说明同意或拒绝退款的依据').fill('新会话重新核对后审核');await admin.getByRole('button',{name:'审核通过并申请微信退款',exact:true}).click();await admin.locator('.el-message-box').getByRole('button',{name:'确定',exact:true}).click();await admin.getByText('微信退款处理中',{exact:true}).waitFor();await admin.locator('.refund-panel .el-loading-mask').waitFor({state:'hidden'});await admin.waitForLoadState('networkidle');await admin.screenshot({path:path.join(qa.out,'workflow-refund-processing.png'),fullPage:true});pass('approval-shows-processing-not-false-refunded-success')
 const buyer=await context.newPage();await buyer.setViewportSize({width:390,height:844});monitor(buyer);await customer(buyer)
 await buyer.goto(process.env.QICAI_H5_URL+`/#/pages/buyer/delivery?id=${fixture.orderId}`,{waitUntil:'networkidle'});await buyer.getByText('正在核实微信退款结果，请稍后重新进入查看',{exact:true}).waitFor();pass('buyer-sees-real-pending-refund-after-new-login')
 await admin.getByRole('button',{name:'查询退款结果',exact:true}).click();await admin.getByText('退款成功',{exact:true}).waitFor();await admin.locator('.refund-panel .el-loading-mask').waitFor({state:'hidden'});await admin.waitForLoadState('networkidle');await admin.reload({waitUntil:'networkidle'});await detail();await admin.getByText('退款成功',{exact:true}).waitFor();await admin.getByText('退款记录',{exact:true}).click();await admin.getByText(/微信已确认退款状态：SUCCESS/).waitFor();await admin.getByText(/微信已确认退款状态：SUCCESS/).scrollIntoViewIfNeeded();// The panel removes its transition class at the end of the movement. Wait for the final layout.
 await admin.locator('.el-collapse-item__wrap').evaluate(async el=>{
  await Promise.all(el.getAnimations({subtree:true}).map(a=>a.finished.catch(e=>{if(e.name!=='AbortError') throw e})))
 })
 await admin.getByText(/微信已确认退款状态：SUCCESS/).waitFor()
 await admin.locator('.refund-panel .el-loading-mask').waitFor({state:'hidden'});await admin.waitForLoadState('networkidle');await admin.screenshot({path:path.join(qa.out,'workflow-refund-success-audit.png'),fullPage:true})
 await buyer.reload({waitUntil:'networkidle'});await buyer.getByText('微信已确认全额退款成功，请在微信账单核对',{exact:true}).waitFor();await buyer.screenshot({path:path.join(qa.out,'workflow-buyer-refunded.png'),fullPage:true});pass('admin-and-buyer-refunded-result-and-audit-survive-refresh')
 const driver=await context.newPage();await driver.setViewportSize({width:390,height:844});monitor(driver)
 await driver.goto(process.env.QICAI_H5_URL+'/#/pages/auth/login?audience=courier',{waitUntil:'networkidle'});await driver.locator('uni-input').filter({hasText:'请输入手机号'}).locator('input').fill(fixture.courierPhone);await driver.locator('uni-input').filter({hasText:'请输入密码'}).locator('input').fill('QcPayment2026!');await driver.getByText('登录',{exact:true}).click();await driver.waitForURL(/pages\/courier\/home/);await driver.waitForLoadState('networkidle')
 await driver.goto(process.env.QICAI_H5_URL+`/#/pages/courier/task?id=${fixture.taskId}`,{waitUntil:'networkidle'});await driver.locator('uni-textarea').filter({hasText:'填写实际异常情况，例如车辆故障'}).locator('textarea').fill('隔离测试车辆故障');await driver.getByText('上报配送异常',{exact:true}).click();await driver.getByText('配送已暂停',{exact:true}).waitFor();await proofReadyBeforeReload(driver);await driver.reload({waitUntil:'networkidle'});await driver.getByText('配送已暂停',{exact:true}).waitFor()
 await buyer.goto(process.env.QICAI_H5_URL+'/#/pages/buyer/orders',{waitUntil:'networkidle'});const deliveryRow=buyer.locator('.order').filter({hasText:'订单 '+fixture.deliveryOrderId});const deliveryRequest=buyer.waitForResponse(r=>new URL(r.url()).pathname===`/qicai/mobile/orders/${fixture.deliveryOrderId}`);await deliveryRow.locator('.order__buttons .primary').click();await (await deliveryRequest).finished();await buyer.getByText('配送异常处理中',{exact:true}).waitFor();const receive=buyer.locator('uni-button').filter({hasText:/^确认收货$/});assert.notEqual(await receive.getAttribute('disabled'),null);await buyer.screenshot({path:path.join(qa.out,'workflow-exception-buyer.png'),fullPage:true});pass('courier-exception-real-request-blocks-customer-receipt-after-refresh')
 await driver.getByText('恢复至待收货',{exact:true}).click();await driver.locator('.uni-modal__btn_primary').click();await driver.getByText('继续配送',{exact:true}).waitFor();await proofReadyBeforeReload(driver);await driver.reload({waitUntil:'networkidle'});await driver.getByText('继续配送',{exact:true}).waitFor();await buyer.reload({waitUntil:'networkidle'});assert.equal(await receive.getAttribute('disabled'),null);await buyer.locator('.delivery-hero__title').filter({hasText:'配送中，等待收货'}).waitFor();await buyer.locator('.delivery-hero__copy').filter({hasText:'配送员正在配送，请保持电话畅通'}).waitFor();await buyer.screenshot({path:path.join(qa.out,'workflow-exception-recovered.png'),fullPage:true});pass('courier-resumes-original-phase-and-buyer-timeline-can-show-repeated-phase')
 assert.equal(externalPreloadRequests.length,0);assert.equal(await buyer.evaluate(()=>getComputedStyle(document.body,'::after').animationName),'none');assert.equal(errors.length,0,JSON.stringify(errors));assert(!network.some(r=>r.status>=400),JSON.stringify(network));pass('workflow-browser-no-page-console-or-request-errors-and-no-unused-external-preload')
}catch(e){if(browser){let i=0;for(const c of browser.contexts())for(const p of c.pages()){try{await p.screenshot({path:path.join(qa.out,`workflow-failure-${++i}.png`),fullPage:true});fs.writeFileSync(path.join(qa.out,`workflow-failure-${i}.txt`),await p.locator('body').innerText())}catch{}}}results.push({name:'workflow-browser',passed:false,error:e.stack});process.exitCode=1}finally{if(browser)await browser.close();fs.writeFileSync(path.join(qa.out,'workflow-browser-results.json'),JSON.stringify({kind:'real Chromium pages, real proxied HTTP/MySQL; synthetic provider only',results,errors,network,externalPreloadRequests},null,2));console.log(JSON.stringify(results,null,2))}})()
