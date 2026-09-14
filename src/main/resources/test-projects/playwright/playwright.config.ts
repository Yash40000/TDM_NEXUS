import { defineConfig, devices } from '@playwright/test';
import path from 'node:path';
const baseURL=process.env.FORGE_TEST_BASE_URL;
if(!baseURL) throw new Error('Set FORGE_TEST_BASE_URL to your authorized test environment.');
const url=new URL(baseURL);
if(!['http:','https:'].includes(url.protocol)||url.username||url.password) throw new Error('Use an HTTP(S) origin without embedded credentials.');
const artifacts=process.env.FORGE_TEST_ARTIFACTS||'reports';
const channel=process.env.FORGE_BROWSER_CHANNEL;
if(channel&&!['chrome','msedge'].includes(channel))throw new Error('Choose chrome or msedge, or leave FORGE_BROWSER_CHANNEL unset for bundled Chromium.');
export default defineConfig({
  testDir:'./tests', workers:1, fullyParallel:false, retries:0, forbidOnly:true, timeout:30000,
  outputDir:path.join(artifacts,'artifacts'),
  reporter:[['list'],['junit',{outputFile:path.join(artifacts,'junit.xml')}],['html',{outputFolder:path.join(artifacts,'html'),open:'never'}]],
  use:{baseURL,trace:'retain-on-failure',screenshot:'only-on-failure'},
  projects:[{name:channel||'chromium',use:{...devices['Desktop Chrome'],...(channel?{channel}:{})}}]
});
