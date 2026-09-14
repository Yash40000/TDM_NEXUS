const baseUrl=process.env.FORGE_TEST_BASE_URL;
if(!baseUrl) throw new Error('Set FORGE_TEST_BASE_URL to your authorized test environment.');
const url=new URL(baseUrl);
if(!['http:','https:'].includes(url.protocol)||url.username||url.password) throw new Error('Use HTTP(S), without embedded credentials.');
export const config={runner:'local',specs:['./tests/*.js'],maxInstances:1,baseUrl,
  capabilities:[{browserName:'chrome','goog:chromeOptions':{args:['--headless=new']}}],
  framework:'mocha',mochaOpts:{timeout:30000},connectionRetryCount:0,
  reporters:['spec',['junit',{outputDir:'reports'}]]};
