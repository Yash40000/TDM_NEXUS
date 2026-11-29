const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const assert=require('node:assert/strict');const fs=require('node:fs/promises');
(async()=>{
 const browser=await chromium.launch({headless:true,channel:process.env.PLAYWRIGHT_CHANNEL||'msedge'});
 try{
 const context=await browser.newContext({viewport:{width:1440,height:1000}});const page=await context.newPage();const errors=[];page.on('pageerror',e=>errors.push(e.message));
 await page.goto('http://127.0.0.1:19092');await page.locator('[data-journey="0"]').click();await page.locator('#plan').click();await page.locator('#run-status').filter({hasText:'PLANNED'}).waitFor();
 assert.equal(await page.locator('#launch').isDisabled(),true);await page.locator('#reviewed').check();await page.locator('#launch').click();await page.locator('#run-status').filter({hasText:'COMPLETED'}).waitFor({timeout:30000});
 await page.locator('#test').click();await page.getByText('All checks passed',{exact:false}).waitFor({timeout:30000});
 await fs.mkdir('evidence',{recursive:true});await page.screenshot({path:'evidence/workbench.png',fullPage:true});
 await page.goto('http://127.0.0.1:19091');await page.locator('[data-customer]').first().waitFor();await page.locator('#amount').fill('0');await page.locator('#submit-transaction').click();await page.locator('#transaction-result.error').waitFor();
 await page.locator('#search').fill('not-a-customer');await page.getByText('No matching customers').waitFor();await page.locator('#search').fill('');
 const payload=await (await context.request.get('http://127.0.0.1:19091/api/data?environment=QA&count=500')).json();
 const checking=payload.accounts.find(a=>a.product==='CHECKING'&&a.status==='ACTIVE'&&a.balance>=25),savings=payload.accounts.find(a=>a.customerId===checking.customerId&&a.product==='SAVINGS');
 await page.locator('#search').fill(checking.customerId);await page.locator('[data-customer]').first().click();await page.locator('#from-account').selectOption(checking.id);await page.locator('#to-account').selectOption(savings.id);await page.locator('#amount').fill('25');await page.locator('#request-id').fill('ui-'+Date.now());await page.locator('#submit-transaction').click();await page.locator('#transaction-result').filter({hasText:'COMPLETED'}).waitFor();
 await page.waitForFunction(({id,amount})=>document.querySelector(`[data-balance="${id}"]`)?.textContent===`$${amount.toFixed(2)}`,{id:checking.id,amount:checking.balance-25});
 assert.equal(await page.locator(`[data-balance="${savings.id}"]`).textContent(),`$${(savings.balance+25).toFixed(2)}`);
 await page.locator('#submit-transaction').click();await page.getByText('safely replayed',{exact:false}).waitFor();assert.equal(await page.locator(`[data-balance="${checking.id}"]`).textContent(),`$${(checking.balance-25).toFixed(2)}`);await page.screenshot({path:'evidence/bank.png',fullPage:true});
 await page.setViewportSize({width:390,height:844});await page.screenshot({path:'evidence/bank-mobile.png',fullPage:true});assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'Mobile bank horizontal overflow');
 await page.goto('http://127.0.0.1:19092');await page.locator('#history').getByRole('button',{name:'Open'}).first().waitFor();assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'Mobile workbench horizontal overflow');await page.screenshot({path:'evidence/workbench-mobile.png',fullPage:true});
 assert.deepEqual(errors,[]);console.log('PASS browser request → review → hydrate → test; bank validation; responsive layouts.');
 }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
