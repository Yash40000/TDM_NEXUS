import {test,expect} from '@playwright/test';
test('test project library searches and downloads without claiming managed execution',async({page},testInfo)=>{
  await page.route('**/api/**',route=>{
    const path=new URL(route.request().url()).pathname;
    if(path.endsWith('/download'))return route.fulfill({status:200,contentType:'application/zip',body:'fixture-archive'});
    const body=path==='/api/auth/me'?{authenticated:true,user:{userId:1,username:'admin',displayName:'Admin',roles:['ADMIN'],permissions:['admin.all'],groups:[]}}:path==='/api/api-flows/test-projects'?[{id:'playwright',name:'Playwright',category:'UI + API',description:'Browser and API assertions',version:1,execution:'DOWNLOAD_ONLY'},{id:'k6',name:'k6',category:'Performance',description:'Bounded load profiles',version:1,execution:'DOWNLOAD_ONLY'}]:[];
    return route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(body)});
  });
  await page.goto('/test-library');
  await expect(page.getByRole('heading',{name:'Test project library',exact:true})).toBeVisible();
  await expect(page.getByText(/managed execution not connected yet/)).toBeVisible();
  await page.screenshot({path:testInfo.outputPath('test-project-library.png'),fullPage:true});
  await page.getByRole('textbox',{name:'Search test projects'}).fill('performance');
  await expect(page.getByRole('heading',{name:'Playwright',exact:true})).toHaveCount(0);
  const download=page.waitForEvent('download');await page.getByRole('button',{name:'Download project',exact:true}).click();
  expect((await download).suggestedFilename()).toBe('forge-tests-k6-v1.zip');
});
