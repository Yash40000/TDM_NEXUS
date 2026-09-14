import {readFileSync} from 'node:fs';
import {browser,$,expect} from '@wdio/globals';
const cases=JSON.parse(readFileSync(new URL('../cases.json',import.meta.url),'utf8'));
describe('Configured browser contracts',()=>{
  for(const [index,item] of cases.entries()) it(`${index+1}: ${item.name}`,async()=>{
    if(!item.path.startsWith('/')||item.path.startsWith('//')||item.path.includes('\\')) throw new Error('Use a relative path on the configured origin.');
    await browser.url(item.path);await expect($(item.selector)).toBeDisplayed();
  });
});
