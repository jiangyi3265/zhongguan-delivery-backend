// Real isolated H5 -> HTTP -> MySQL monetary boundary checks; no payment provider.
const qa=require('./acceptance-context.cjs')(),{chromium,test:{expect}}=require('./playwright-runtime.cjs');
const path=require('node:path'),assert=require('node:assert/strict'),cp=require('node:child_process');
const report={pageErrors:[]}
const site=process.env.QICAI_H5_URL
assert.equal(site,'http://127.0.0.1:25187')
const stamp=Date.now().toString().slice(-8),phone='183'+stamp,password='CartTest2026!';let browser, testPage;
function sql(text){return cp.execFileSync('mysql',['--no-defaults','--protocol=TCP','--host=127.0.0.1','--port=13319','--user=root','--default-character-set=utf8mb4','--batch','--raw','--skip-column-names','qicai_acceptance'],{input:text,encoding:'utf8',windowsHide:true}).trim()}
async function api(url,method='GET',body,token,admin=false){const r=await fetch(qa.base+url,{method,headers:{'X-Qicai-Privacy-Accepted':'1','X-Qicai-Privacy-Version':'2026-10-27.1','content-type':'application/json',...(token?{[admin?'Authorization':'X-Qicai-Token']:admin?'Bearer '+token:token}:{})},body:body===undefined?undefined:JSON.stringify(body),signal:AbortSignal.timeout(15000)});const b=await r.json();assert(r.ok&&b.code===200,JSON.stringify(b));return b.data??b}
(async()=>{try{
 assert.equal(sql("SELECT CONCAT(@@port,'/',DATABASE())"),'13319/qicai_acceptance');const admin=(await api('/login','POST',{username:'admin',password:qa.password})).token;
 const sms=await api('/qicai/mobile/auth/sms','POST',{phone,audience:'consumer'});await api('/qicai/mobile/auth/register','POST',{phone,password,audience:'consumer',contactName:'购物车验收',address:'隔离验收地址',smsCode:sms.devCode});const customer=await api('/qicai/mobile/auth/login','POST',{phone,password,audience:'consumer'})
 const settings=await api('/qicai/admin/store-settings','GET',undefined,admin,true)
 await api('/qicai/admin/store-settings','PUT',{version:settings.version,purchaseEnabled:true,businessEntryVisible:true,courierEntryVisible:false},admin,true)
 const ids=[]
 for(const [sku,name,unit,price] of [['30','南美白虾 30/40 1.5kg','盒',59.9],['50','南美白虾 40/50 1.5kg','盒',54.8],['10','原切银鳕鱼 500g','袋',48]]) {
   const item=await api('/qicai/admin/products','POST',{sku:'CART-'+stamp+'-'+sku,name,category:'海鲜',unit,stock:10,businessPrice:35,consumerPrice:price,status:'ACTIVE'},admin,true)
   ids.push(item.id)
 }
 const coupon=await api('/qicai/admin/coupons','POST',{name:'购物车满150减10',audience:'consumer',thresholdAmount:150,discountAmount:10,validFrom:'2020-01-01 00:00:00',validTo:'2099-12-31 23:59:59',status:'ACTIVE'},admin,true)
 await api('/qicai/mobile/coupons/'+coupon.id+'/claim','POST',{},customer.token)
 if(!Number(sql("SELECT COUNT(*) FROM qc_forward_warehouse WHERE status='ACTIVE'")))sql("INSERT INTO qc_forward_warehouse(name,address,district,latitude,longitude,status) VALUES('春熙路仓','春熙路一号','锦江区',30.6,104.1,'ACTIVE')")

 browser=await chromium.launch({headless:true,...(process.env.QICAI_TEST_BROWSER ? {executablePath:process.env.QICAI_TEST_BROWSER} : {})});const page=await browser.newPage({viewport:{width:390,height:844}});testPage=page;page.setDefaultTimeout(15000);page.on('pageerror',e=>report.pageErrors.push(e.message));
 await page.goto(process.env.QICAI_H5_URL+'/#/pages/auth/login?audience=consumer',{waitUntil:'networkidle'});await page.locator('.privacy-check, .login input').first().waitFor({state:'visible'});if(await page.locator('.privacy-check').isVisible()){await page.locator('.privacy-check').click();await page.getByText('同意并继续',{exact:true}).click();}await page.locator('.login input').nth(0).fill(phone);await page.locator('.login input').nth(1).fill(password);await page.locator('.login__button').click();await expect(page).toHaveURL(/pages\/buyer\/home/);
 const view=async url=>{await page.goto('about:blank'); await page.goto(site+'/#/pages/'+url)}
 const snap=async name=>page.screenshot({path:path.join(qa.out,name+'.png'),animations:'disabled'})
 const loc=s=>page.locator(s),button=s=>page.locator('uni-button').filter({hasText:s}).first()
 const cart=loc('.cart-row'),buy=button('加入购物车')
 await expect(loc('.tabbar')).toContainText('购物车')
 for(const [index,id] of ids.entries()) {
   await view((index===0?'catalog':'buyer')+'/product?id='+id)
   await expect(page.locator('.catalog-detail__name,.product-name').first()).toContainText(['30/40','40/50','银鳕鱼'][index])
   await expect(buy).toBeEnabled()
   await buy.click()
   await expect(loc('.cart-link')).toContainText(String(index+1))
 }
 await snap('detail')
 await loc('.cart-link').click()
 await expect(cart).toHaveCount(3)
 await cart.first().locator('.check-area').click()
 await cart.last().locator('.step uni-button').last().click()
 await expect(loc('.sum')).toContainText('174.60')
 await loc('.select-all').click()
 await expect(loc('.sum')).toContainText('222.60')
 await cart.first().locator('.check-area').click()
 await page.reload()
 await expect(loc('.sum')).toContainText('174.60')
 for(const [width,height] of [[320,568],[390,844]]) {
   await page.setViewportSize({width,height})
   await expect(loc('.cart-footer')).toBeVisible()
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),true)
   await snap('cart-'+width)
 }
 await button('去结算').click()
 await expect(loc('.checkout-cart .goods')).toHaveCount(2)
 await expect(loc('.checkout-action__price')).toContainText('174.60')
 await loc('.district-option').first().click()
 await loc('.warehouse-option').first().click()
 await button('确认仓点').click()
 await button('购物车满150减10').click()
 await expect(loc('.checkout-action__price')).toContainText('164.60')
 await loc('.checkout-cart').scrollIntoViewIfNeeded()
 await snap('cart-confirm')
 const [response]=await Promise.all([page.waitForResponse(r=>r.request().method()==='POST' && r.url().endsWith('/orders')),button('提交订单').click()])
 const sent=response.request().postDataJSON(),body=await response.json()
 assert.equal(response.status(),201,body.msg)
 assert.equal(sent.expectedPayableAmount,'164.60')
 assert.deepEqual(sent.items,[{productId:ids[1],quantity:1,expectedUnitPrice:'54.80'},{productId:ids[0],quantity:2,expectedUnitPrice:'59.90'}])
 assert.ok(sent.forwardWarehouseId && sent.customerCouponId)
 assert.equal(body.data.items.length,2)
 assert.equal(Number(body.data.payableAmount),164.60)
 assert.equal(sql('SELECT COUNT(*) FROM qc_order_item WHERE order_id='+body.data.id),'2')
 await expect(page).toHaveURL(/buyer\/orders/)
 await expect(loc('.order__goods')).toHaveCount(1)
 await expect(loc('.order__goods')).toContainText('共 2 种商品')
 await loc('.order__goods').click()
 await expect(loc('.receipt')).toContainText('164.60')
 await expect(loc('.receipt')).toContainText('119.80')
 await loc('.receipt').scrollIntoViewIfNeeded()
 await snap('cart-receipt')
 await view('buyer/cart')
 await expect(cart).toHaveCount(1)
 await expect(cart).toContainText('银鳕鱼')
 sql('UPDATE qc_product SET stock=0 WHERE id='+ids[2])
 await page.reload()
 await expect(cart).toContainText('暂时缺货')
 await expect(button('去结算')).toHaveAttribute('disabled',/.*/)
 await loc('.remove').click()
 await page.locator('.uni-modal__btn_primary').click()
 await expect(page.getByText('购物车还是空的')).toBeVisible()
 assert.deepEqual(report.pageErrors,[])
 console.log('PASS real isolated cart + two authenticated product views, selection, reload, cents, coupon, one order, itemized receipt, unselected line, out-of-stock and removal')
 } catch(err){
   if(testPage){await testPage.screenshot({path:path.join(qa.out,'cart-error.png')});console.log('Page errors',report.pageErrors)}
   throw err
 } finally {await browser?.close()}
})().catch(e=>{console.error(e);process.exitCode=1})
