// Run in a disposable checkout. Do not touch an existing launcher or saved credentials.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {existsSync} from 'node:fs';
import {setTimeout as delay} from 'node:timers/promises';
import {join} from 'node:path';
import {root, work, project, terminate, win} from './runtime.mjs';

const url = 'http://127.0.0.1:17829';
assert.ok(!existsSync(join(root,'.zhixing-local','keys.json')));
assert.equal(await fetch(url).then(()=>true,()=>false),false);
const cmd = win ? ['cmd.exe','/d','/c','一键启动.bat','--no-open'] : ['./一键启动.command','--no-open'];
const app = spawn(cmd[0],cmd.slice(1),{stdio:'inherit',cwd:root,detached:!win,
  env:{...process.env,ZHIXING_CONVERSATION_DB_PATH:join(work,'test-db')}});
try {
  let page;
  for(let i=0;i<90 && !page;i++){
    await delay(500);
    assert.equal(app.exitCode,null);
    page=await fetch(url).then(r=>r.text(),()=>null);
  }
  const token = page.match(/nonce="([0-9a-f]+)"/)[1];
  const control=async(action,options={})=>{
    const response=await fetch(url+'/control',{method:'POST',headers:{Origin:url,'X-Launcher':token},
      body:JSON.stringify({action,...options})});
    assert.equal(response.status,200);
    return response.json();
  };
  assert.equal((await fetch(url+'/control',{method:'POST'})).status,403);
  const fixture='launcher-test-only';
  const saved=await control('save',{amap:fixture});
  assert.deepEqual(saved.saved,['amap']);
  assert.ok(!JSON.stringify(saved).includes(fixture));
  assert.deepEqual((await control('clear')).saved,[]);
  let status=await control('start',{target:'both',demo:true});
  for(let i=0;i<900 && status.phase==='building';i++){
    await delay(1000);
    status=await control('status');
  }
  assert.equal(status.phase,'running',status.message);
  assert.ok(existsSync(join(project,'app.json')));
  assert.ok((await fetch(status.base+'/web/index.html')).ok);
  assert.equal((await (await fetch(status.base+'/api/places?scope=CAMPUS&routableOnly=true')).json()).items.length,6);
  await control('stop');
  for(let i=0;i<30 && status.phase!=='idle';i++){
    await delay(500);
    status=await control('status');
  }
  assert.equal(status.phase,'idle');
  console.log('Launcher smoke passed');
} finally { terminate(app); }
