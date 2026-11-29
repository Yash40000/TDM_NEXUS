const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');const assert=require('node:assert/strict');const {randomUUID}=require('node:crypto');const fs=require('node:fs/promises');
(async()=>{const browser=await chromium.launch({headless:true,channel:process.env.PLAYWRIGHT_CHANNEL||'msedge'});const evidence=[];try{
 const context=await browser.newContext({viewport:{width:1440,height:1000}});const page=await context.newPage();
 for(const scenario of ['STANDARD','BOUNDARY','ZERO_BALANCE','BLOCKED_ACCOUNT']){
  // Test setup calls Nexus at runtime; no customer IDs, amounts or account fixtures are hard-coded.
  const prepared=await context.request.post('http://127.0.0.1:19092/api/fixtures',{data:{requestId:randomUUID(),operation:'transfer',scenario,delivery:'HYDRATE_QA'}});assert.equal(prepared.status(),200);const f=await prepared.json();
  await page.goto(f.uiUrl);await page.locator(`[data-customer="${f.data.customers[0].id}"].selected`).waitFor();
  assert.equal(await page.locator('#from-account').inputValue(),f.payload.accountId);assert.equal(await page.locator('#to-account').inputValue(),f.payload.destinationId);assert.equal(Number(await page.locator('#amount').inputValue()),f.payload.amount);assert.equal(await page.locator('#request-id').inputValue(),f.payload.requestId);
  const response=page.waitForResponse(r=>r.url().endsWith(f.path)&&r.request().method()==='POST');await page.locator('#submit-transaction').click();assert.equal((await response).status(),f.expectedStatus);
  if(f.expectedStatus===200){const original=f.data.accounts.find(a=>a.id===f.payload.accountId);await page.waitForFunction(({id,balance})=>document.querySelector(`[data-balance="${id}"]`)?.textContent===`$${balance.toFixed(2)}`,{id:original.id,balance:original.balance-f.payload.amount});await page.locator('#submit-transaction').click();await page.getByText('safely replayed',{exact:false}).waitFor();}else{await page.locator('#transaction-result.error').waitFor();}
  evidence.push({scenario,requestId:f.requestId,runId:f.runId,payload:f.payload,expectedStatus:f.expectedStatus});console.log('PASS fresh UI transaction: '+scenario);
 }
 await fs.mkdir('evidence',{recursive:true});await fs.writeFile('evidence/on-demand-ui.json',JSON.stringify(evidence,null,2));await page.screenshot({path:'evidence/on-demand-ui.png',fullPage:true});
 // Also verify the presenter can generate and run a payload without a command line.
 await page.goto('http://127.0.0.1:19092');await page.locator('#jit-prepare').click();await page.locator('#jit-open').waitFor();await page.locator('#jit-execute').click();await page.locator('#jit-result').filter({hasText:'PASS'}).waitFor();await page.screenshot({path:'evidence/on-demand-workbench.png',fullPage:true});
}finally{await browser.close();}})().catch(e=>{console.error(e);process.exitCode=1;});
