import { expect, test } from '@playwright/test';
for (const engine of ['POSTGRES','ORACLE']) test(`${engine}: masked sync previews, saves paused, then starts explicitly`,async({page})=>{
  const writes: string[]=[];
  await page.route('**/api/**',async route=>{
    const path=new URL(route.request().url()).pathname;let body:unknown=[];
    if(path==='/api/auth/me')body={authenticated:true,user:{userId:1,username:'admin',roles:['ADMIN'],permissions:['admin.all']}};
    if(path==='/api/datasources')body=[{id:1,name:'Source PG',kind:engine,role:'SOURCE'},{id:2,name:'Target PG',kind:engine,role:'TARGET'}];
    if(path.endsWith('/schemas'))body=[{schema:'demo'}];if(path.endsWith('/tables'))body=[{table:'customers'}];
    if(path==='/api/policies')body=[{id:10,name:'Customer protection'}];
    if(path==='/api/cdc/datasources/1/status')body={dataSourceId:1,active:true,status:'ACTIVE',bufferedChanges:0,rowsCaptured:0};
    if(path==='/api/cdc/datasources/1/preflight')body={ok:true,messages:[]};
    if(path==='/api/cdc/masked-syncs/preview'){writes.push('preview');body={message:'Initial load requires empty target tables.',unmaskedColumns:{customers:['id']},plan:{tables:[{source:'customers',target:'customers',rules:[{column:'name',function:'FULL_NAME'}]}]}};}
    if(path==='/api/cdc/masked-syncs'&&route.request().method()==='POST'){writes.push('save');expect(route.request().postDataJSON().acknowledgeUnmaskedColumns).toBe(true);body={id:'demo'};}
    if(path==='/api/cdc/masked-syncs'&&route.request().method()==='GET')body=writes.includes('save')?[{id:'demo',name:'Continuous masked copy',status:'PAUSED',checkpoint:0,rows_loaded:0,target_id:2}]:[];
    if(path==='/api/cdc/masked-syncs/demo/start'){writes.push('start');body={};}
    await route.fulfill({contentType:'application/json',body:JSON.stringify(body)});
  });
  await page.goto('/cdc');await page.getByRole('textbox',{name:'Source',exact:true}).click();await page.getByRole('option',{name:/Source PG/}).click();
  await page.getByRole('button',{name:'New masked sync'}).click();const dialog=page.getByRole('dialog',{name:'Create continuous masked sync'});
  await expect(dialog.getByRole('button',{name:'Save paused sync'})).toBeDisabled();
  for(const [label,option] of [['Source schema','demo'],['Target database','Target PG'],['Target schema','demo'],['Masking policy','Customer protection'],['Source tables','customers']]){
    await dialog.getByRole('textbox',{name:label,exact:true}).click();await page.getByRole('option',{name:option,exact:true}).click();
  }
  await dialog.getByRole('button',{name:'Validate & preview mapping'}).click();await expect(dialog.getByText('Copied unchanged',{exact:true})).toBeVisible();
  await expect(dialog.getByRole('button',{name:'Save paused sync'})).toBeDisabled();
  await dialog.getByRole('checkbox').check();await dialog.getByRole('button',{name:'Save paused sync'}).click();await expect(dialog).not.toBeVisible();
  expect(writes).toEqual(['preview','save']);await page.getByRole('button',{name:'Start',exact:true}).click();await expect.poll(()=>writes).toEqual(['preview','save','start']);
});
