const {chromium,expect}=require('./playwright-runtime.cjs').test
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path')
const base=process.env.QICAI_BASE_URL,out=process.env.QICAI_EVIDENCE_DIR,password=process.env.QICAI_ADMIN_PASSWORD
assert.equal(process.env.QICAI_ISOLATED_TEST,'1');assert.equal(base,'http://127.0.0.1:15190')
const consent={'X-Qicai-Privacy-Accepted':'1','X-Qicai-Privacy-Version':'2026-10-27.1'}
let admin,customer,business,browser;const checks=[],errors=[]
async function call(url,method='GET',body,token=admin,isAdmin=true,expected=200){const r=await fetch(base+url,{method,headers:{'Content-Type':'application/json',...consent,...(token?{[isAdmin?'Authorization':'X-Qicai-Token']:isAdmin?'Bearer '+token:token}:{})},body:body===undefined?undefined:JSON.stringify(body)});const j=await r.json();assert.equal(j.code,expected,url+' '+j.msg);return j.data??j}
const a=(url,method,body,code)=>call('/qicai/admin'+url,method,body,admin,true,code)
const m=(url,method,body,token=customer,code)=>call('/qicai/mobile'+url,method,body,token,false,code)
const pass=s=>{checks.push(s);console.log('PASS '+s)}
;(async()=>{try{
 admin=(await call('/login','POST',{username:'admin',password},null)).token
 customer=(await m('/auth/login','POST',{audience:'consumer',phone:'13810101110',password},null)).token
 business=(await m('/auth/login','POST',{audience:'business',phone:'13810101111',password},null)).token
 const initial=await a('/store-settings');assert.equal(initial.purchaseEnabled,false)
 assert((await m('/catalog/products?pageNum=1&pageSize=20',undefined,undefined,null)).rows.length>0)
 await m('/catalog/products/1',undefined,undefined,null,409)
 await m('/products/1',undefined,undefined,customer,409);await m('/products/1',undefined,undefined,business,409)
 const payload={productId:1,quantity:1,contactName:'关闭开关测试',contactPhone:'13810101110',deliveryAddress:'测试地址',idempotencyKey:'closed-purchase'}
 await m('/orders','POST',payload,customer,409);await m('/orders','POST',payload,business,409)
 pass('默认关闭；商品列表可浏览，个人和企业的详情及新下单接口均被拦截')
 browser=await chromium.launch({headless:true,executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe'})
 const page=await browser.newPage({viewport:{width:1440,height:950}})
 page.on('pageerror',e=>errors.push(e.message))
 await page.goto(process.env.QICAI_ADMIN_URL+'/login');await page.getByPlaceholder('账号').fill('admin');await page.getByPlaceholder('密码').fill(password);await page.getByRole('button',{name:/登.*录/}).click();await page.waitForURL(/index/)
 await page.goto(process.env.QICAI_ADMIN_URL+'/qicai/dashboard')
 const row=page.locator('[data-feature="purchaseEnabled"]'),toggle=row.locator('.el-switch__core')
 await expect(row).toContainText('已关闭');await expect(row.getByRole('switch')).toBeEnabled();await toggle.click();await expect(row).toContainText('已开启')
 const enabled=await a('/store-settings');assert.equal(enabled.purchaseEnabled,true);assert.equal(enabled.businessEntryVisible,initial.businessEntryVisible);assert.equal(enabled.courierEntryVisible,initial.courierEntryVisible)
 await a('/store-settings','PUT',{...initial,purchaseEnabled:true},409)
 const warehouse=await a('/forward-warehouses','POST',{name:'购买开关测试仓',address:'南京测试地址',latitude:32.1,longitude:118.8,coordinateSystem:'GCJ-02',status:'ACTIVE',sortOrder:0,openingHours:'全天'})
 const orderBody={...payload,forwardWarehouseId:warehouse.id,forwardWarehouseVersion:warehouse.version,idempotencyKey:'enabled-purchase'}
 const order=await m('/orders','POST',orderBody);assert(order.id);assert(order.pickupCode)
 const bOrder=await m('/orders','POST',{...payload,idempotencyKey:'enabled-business'},business);assert(bOrder.id)
 const mobile=await browser.newPage({viewport:{width:390,height:844}});mobile.on('pageerror',e=>errors.push(e.message))
 await mobile.goto(process.env.QICAI_H5_URL+'/#/pages/catalog/product?id=1',{waitUntil:'networkidle'})
 await expect(mobile.locator('.catalog-detail__name')).toBeVisible();await expect(mobile.locator('uni-button').filter({hasText:/^立即购买$/})).toBeVisible()
 pass('后台真实开启成功；不改动原有入口开关；页面恢复、B/C下单成功；过期版本修改被拒绝')
 await toggle.click();await expect(row).toContainText('已关闭')
 await page.screenshot({path:path.join(out,'purchase-switch-admin-closed.png'),fullPage:true})
 await mobile.locator('uni-button').filter({hasText:/^立即购买$/}).click()
 await expect(mobile.locator('.catalog-detail__name')).toHaveCount(0)
 await expect(mobile.getByText('商品详情与在线购买暂未开放',{exact:true}).first()).toBeVisible()
 for(const route of ['/pages/catalog/product?id=1','/pages/buyer/product?id=1','/pages/buyer/checkout?id=1']){
   await mobile.goto(process.env.QICAI_H5_URL+'/#'+route,{waitUntil:'networkidle'})
   await expect(mobile.locator('uni-button').filter({hasText:/^(立即购买|立即采购|提交订单)$/})).toHaveCount(0)
   await expect(mobile.getByText(/^(商品详情与)?在线购买暂未开放$/).first()).toBeVisible()
   assert.equal(await mobile.locator('input,textarea').count(),0)
 }
 await mobile.screenshot({path:path.join(out,'checkout-disabled.png'),fullPage:true})
 await m('/orders','POST',{...orderBody,idempotencyKey:'after-close'},customer,409)
 await m('/orders/'+order.id+'/wechat-prepay','POST',undefined,customer,409)
 const recovered=await m('/orders','POST',orderBody);assert.equal(recovered.id,order.id);assert.equal(recovered.pickupCode,order.pickupCode)
 assert.equal((await m('/orders/'+order.id)).pickupCode,order.pickupCode)
 assert.equal((await m('/orders/'+order.id+'/payment')).paymentStatus,order.paymentStatus)
 pass('已打开页面在点击购买时也被关闭；旧链接不可显示详情、收货表单或提交入口；服务端拒绝购买和支付，原订单及提货码保留')
 await mobile.goto(process.env.QICAI_H5_URL+'/',{waitUntil:'networkidle'});const catalog=await m('/catalog/products?pageNum=1&pageSize=20',undefined,undefined,null);assert(catalog.rows.length>0)
 assert.equal((await a('/products?keyword=JG-DY')).rows.length,1)
 await toggle.click();await expect(row).toContainText('已开启')
 await mobile.goto(process.env.QICAI_H5_URL+'/#/pages/catalog/product?id=1',{waitUntil:'networkidle'});await expect(mobile.locator('.catalog-detail__name')).toBeVisible()
 await toggle.click();await expect(row).toContainText('已关闭')
 const closed=await a('/store-settings');assert.equal(closed.purchaseEnabled,false)
 // Older admin clients omit the new field; their saves must retain its current state.
 await a('/store-settings','PUT',{businessEntryVisible:closed.businessEntryVisible,courierEntryVisible:closed.courierEntryVisible,version:closed.version})
 assert.equal((await a('/store-settings')).purchaseEnabled,false)
 pass('开关可再次开启和关闭；旧后台提交不会意外重新开启；商品管理与商品列表保留')
 assert.deepEqual(errors,[])
}finally{if(browser)await browser.close();fs.writeFileSync(path.join(out,'purchase-switch-results.json'),JSON.stringify({checks,errors},null,2))}})().catch(e=>{console.error(e);process.exitCode=1})
