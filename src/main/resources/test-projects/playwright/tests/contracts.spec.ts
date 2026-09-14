import { test, expect } from '@playwright/test';
import cases from '../cases.json';
const safePath=(path:string)=>{if(!path.startsWith('/')||path.startsWith('//')||path.includes('\\')) throw new Error('Test paths must stay on the configured origin.');return path;};
for(const [index,item] of cases.ui.entries()) test(`UI ${index+1}: ${item.name}`,async({page})=>{
  await page.goto(safePath(item.path));
  await expect(page.locator(item.selector)).toBeVisible();
  await expect(page.locator(item.selector)).not.toBeEmpty();
});
for(const [index,item] of cases.api.entries()) test(`API ${index+1}: ${item.name}`,async({request})=>{
  const response=await request.get(safePath(item.path),{maxRedirects:0});
  expect(response.status()).toBe(item.status);
  if(item.jsonFields.length){const body=await response.json();for(const field of item.jsonFields) expect(body).toHaveProperty(field);}
});
