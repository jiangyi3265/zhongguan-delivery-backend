const {chromium,expect}=require('./playwright-runtime.cjs').test
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path')
const base=process.env.QICAI_BASE_URL,out=process.env.QICAI_EVIDENCE_DIR,password=process.env.QICAI_ADMIN_PASSWORD
assert.equal(process.env.QICAI_ISOLATED_TEST,'1');assert.equal(base,'http://127.0.0.1:15190')
const consent={'X-Qicai-Privacy-Accepted':'1','X-Qicai-Privacy-Version':'2026-10-27.1'}
let admin,customer,courier,browser;const checks=[],errors=[]
async function call(url,method='GET',body,token=admin,isAdmin=true,expected=200){const r=await fetch(base+url,{method,headers:{'Content-Type':'application/json',...consent,...(token?{[isAdmin?'Authorization':'X-Qicai-Token']:isAdmin?'Bearer '+token:token}:{})},body:body===undefined?undefined:JSON.stringify(body)});const j=await r.json();if(expected!==null)assert.equal(j.code,expected,url+' '+j.msg);return expected===null?j:(j.data??j)}
const a=(url,method,body,code)=>call('/qicai/admin'+url,method,body,admin,true,code)
const m=(url,method,body,token=customer,code)=>call('/qicai/mobile'+url,method,body,token,false,code)
const pass=s=>{checks.push(s);console.log('PASS '+s)}
;(async()=>{try{
 admin=(await call('/login','POST',{username:'admin',password},null)).token
 customer=(await m('/auth/login','POST',{audience:'consumer',phone:'13810101110',password},null)).token
 courier=(await m('/courier/login','POST',{phone:'13810104444',password},null)).token
 const people=await a('/couriers'),driver=people.find(c=>c.phone==='13810104444')
 const oldWarehouse=(await a('/forward-warehouses'))[0]
 const warehouse=await a('/forward-warehouses','POST',{name:'导出验证仓',address:'南京新配送地址',latitude:32.1,longitude:118.8,coordinateSystem:'GCJ-02',status:'ACTIVE',sortOrder:1,openingHours:'全天'})
 let seq=0
 const orderAt=(point=warehouse)=>m('/orders','POST',{productId:1,quantity:1,contactName:'=2+2',contactPhone:'13810101110',forwardWarehouseId:point.id,forwardWarehouseVersion:point.version,idempotencyKey:'dispatch-test-'+(++seq)})
 const assign=(order,extra={})=>a('/deliveries/assign','POST',{orderId:order.id,courierId:driver.id,warehouseName:'测试出发仓',warehouseAddress:'取货地址',distanceKm:1,...extra})
 let order=await orderAt(oldWarehouse)
 await a('/deliveries/assign','POST',{orderId:order.id,courierId:driver.id,warehouseName:'出发仓',warehouseAddress:'取货地址',distanceKm:1,destinationWarehouseId:warehouse.id,destinationWarehouseVersion:999,orderVersion:order.version},409)
 let task=await assign(order,{destinationWarehouseId:warehouse.id,destinationWarehouseVersion:warehouse.version,orderVersion:order.version})
 let current=await a('/orders/'+order.id);assert.equal(current.forwardWarehouse.id,warehouse.id);assert.equal(current.deliveryAddress,warehouse.address);assert.equal((await m('/courier/tasks/'+task.id,undefined,undefined,courier)).deliveryAddress,warehouse.address);assert.equal((await m('/orders/'+order.id)).forwardWarehouse.id,warehouse.id)
 pass('更改送达仓同步客户、配送员、订单归属；仓点过期版本被拒绝')
 await a('/deliveries/'+task.id+'?version='+(task.version+1),'DELETE',undefined,409)
 await a('/deliveries/'+task.id+'?version='+task.version,'DELETE')
 assert.equal((await a('/orders/'+order.id)).status,'PENDING_SHIPMENT')
 assert(!(await a('/deliveries')).rows.some(t=>t.id===task.id));assert(!(await m('/courier/tasks?pageNum=1&pageSize=100',undefined,undefined,courier)).rows.some(t=>t.id===task.id))
 const notices=await m('/notices?pageNum=1&pageSize=100',undefined,undefined,courier);assert(notices.rows.some(n=>n.eventType==='WITHDRAWN'));assert(notices.rows.filter(n=>n.orderId===order.id).every(n=>!n.taskId))
 await m('/courier/tasks/'+task.id,undefined,undefined,courier,404)
 const oldTask=task;task=await assign(await a('/orders/'+order.id));assert.notEqual(task.id,oldTask.id)
 await m('/courier/tasks/'+oldTask.id+'/status','PUT',{status:'PICKED_UP'},courier,404)
 pass('撤回恢复待发货、配送员列表移除；重新指派产生新任务，旧页面不能继续取货')
 browser=await chromium.launch({headless:true,executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe'})
 const page=await browser.newPage({viewport:{width:1440,height:1000}});page.on('pageerror',e=>errors.push(e.message));page.on('requestfailed',r=>errors.push(r.url()+': '+r.failure()?.errorText));page.on('console',m=>{if(m.type()==='error')errors.push(m.text())})
 await page.goto(process.env.QICAI_ADMIN_URL+'/login');await page.getByPlaceholder('账号').fill('admin');await page.getByPlaceholder('密码').fill(password);await page.getByRole('button',{name:/登.*录/}).click();await page.waitForURL(/index/)
 const image=await page.screenshot();const form=new FormData();form.append('file',new Blob([image],{type:'image/png'}),'dispatch.png');const upload=await fetch(base+'/qicai/mobile/upload',{method:'POST',headers:{...consent,'X-Qicai-Token':courier},body:form});const uploaded=await upload.json();assert.equal(uploaded.code,200,JSON.stringify(uploaded));const proof=uploaded.data.fileName;assert(proof)
 const pickup=t=>m('/courier/tasks/'+t.id+'/status','PUT',{status:'PICKED_UP',pickupProofUrls:[proof]},courier)
 task=await pickup(task);await a('/deliveries/'+task.id+'?version='+task.version,'DELETE',undefined,409)
 task=await m('/courier/tasks/'+task.id+'/status','PUT',{status:'IN_DELIVERY'},courier);await a('/deliveries/'+task.id+'?version='+task.version,'DELETE',undefined,409)
 task=await m('/courier/tasks/'+task.id+'/status','PUT',{status:'EXCEPTION',note:'测试途中异常'},courier);await a('/deliveries/'+task.id+'?version='+task.version,'DELETE',undefined,409)
 pass('已取货、配送中及途中异常都不能删除')
 const exceptional=await assign(await orderAt());const ex=await m('/courier/tasks/'+exceptional.id+'/status','PUT',{status:'EXCEPTION',note:'取货前异常'},courier)
 await a('/deliveries/'+ex.id+'?version='+ex.version,'DELETE');assert.equal((await a('/orders/'+exceptional.orderId)).status,'PENDING_SHIPMENT')
 for(let i=0;i<3;i++){
   const race=await assign(await orderAt())
   const [removed,picked]=await Promise.all([a('/deliveries/'+race.id+'?version='+race.version,'DELETE',undefined,null),m('/courier/tasks/'+race.id+'/status','PUT',{status:'PICKED_UP',pickupProofUrls:[proof]},courier,null)])
   const state=(await a('/orders/'+race.orderId)).status
   assert(removed.code===200&&picked.code===404&&state==='PENDING_SHIPMENT' || removed.code===409&&picked.code===200&&state==='PICKED_UP',JSON.stringify({removed,picked,state}))
 }
 pass('取货前异常可撤回；并发取货与撤回只有一个成功，订单和任务状态一致')
 const untouched=await orderAt();for(let i=0;i<21;i++)await orderAt()
 await page.goto(process.env.QICAI_ADMIN_URL+'/qicai/orders')
 await page.locator('.directory .entry').filter({hasText:'未分区'}).click()
 await page.locator('.warehouse-folders .el-table__row').filter({hasText:warehouse.name}).getByRole('button',{name:'查看仓内订单'}).click()
 await page.getByPlaceholder('提货码、订单号、联系人或电话').fill(untouched.pickupCode);await page.getByRole('button',{name:'查询',exact:true}).click()
 await page.locator('.el-table__row').filter({hasText:untouched.orderNo}).getByRole('button',{name:'指派配送'}).click()
 const dialog=page.getByRole('dialog',{name:'指派配送员'});await expect(dialog).toContainText(warehouse.name+'（客户原选）');await expect(dialog).toContainText(warehouse.address)
 await dialog.locator('.el-form-item').filter({hasText:'送达前置仓'}).locator('.el-select').click();await page.getByRole('option',{name:oldWarehouse.name,exact:true}).click();await expect(dialog).toContainText(oldWarehouse.address);await expect(page.getByRole('option',{name:oldWarehouse.name,exact:true})).toBeHidden()
 await page.screenshot({path:path.join(out,'dispatch-destination.png'),fullPage:true});await dialog.getByRole('button',{name:'取消',exact:true}).click()
 await page.getByRole('button',{name:'重置',exact:true}).click();await expect(page.locator('.el-table__row')).toHaveCount(20)
 const downloadPromise=page.waitForEvent('download');await page.getByRole('button',{name:'导出 Excel'}).click();const download=await downloadPromise;await download.saveAs(path.join(out,'warehouse-orders.xlsx'))
 const all=await a('/orders?audience=consumer&forwardWarehouseId='+warehouse.id+'&pageSize=100');fs.writeFileSync(path.join(out,'export-expected.json'),JSON.stringify({total:all.total,warehouse:warehouse.name,code:untouched.pickupCode}))
 const filtered=await fetch(base+'/qicai/admin/orders/export?forwardWarehouseId='+warehouse.id+'&keyword='+untouched.pickupCode,{headers:{Authorization:'Bearer '+admin}});assert(filtered.headers.get('content-type').includes('spreadsheetml'));fs.writeFileSync(path.join(out,'filtered-orders.xlsx'),Buffer.from(await filtered.arrayBuffer()))
 await call('/qicai/admin/orders/export?forwardWarehouseId='+warehouse.id,'GET',undefined,courier,false,401)
 pass('真实页面默认原选仓、改选自动带地址，Excel下载成功，非管理员不能导出')
 await page.goto(process.env.QICAI_ADMIN_URL+'/qicai/deliveries')
 const delivered=(await a('/deliveries?status=DELIVERED')).rows[0];assert(delivered)
 let row=page.locator('.el-table__row').filter({hasText:delivered.taskNo});await row.getByRole('button',{name:/查看送达照片/}).click()
 await expect(page.getByRole('dialog',{name:'配送照片'}).locator('.el-image')).toHaveCount(2)
 await page.getByRole('dialog',{name:'配送照片'}).locator('.el-image').first().click();await expect(page.locator('.el-image-viewer__wrapper')).toBeVisible();await page.keyboard.press('Escape')
 await page.screenshot({path:path.join(out,'delivery-photos.png'),fullPage:true});await page.getByRole('dialog',{name:'配送照片'}).locator('.el-dialog__headerbtn').click()
 await row.getByRole('button',{name:'删除',exact:true}).click();await page.getByRole('button',{name:'确定',exact:true}).click();await expect(page.locator('.el-table__row').filter({hasText:delivered.taskNo})).toHaveCount(0)
 assert.equal((await a('/orders/'+delivered.orderId)).status,'COMPLETED')
 pass('送达与取货照片分组显示并可放大；实际删除已送达调度记录，订单保持完成')
 assert.deepEqual(errors,[])
}finally{if(browser)await browser.close();fs.writeFileSync(path.join(out,'dispatch-results.json'),JSON.stringify({checks,errors},null,2))}})().catch(e=>{console.error(e);process.exitCode=1})
