import {createServer} from 'node:http';
import {createServer as tcp} from 'node:net';
import {randomBytes} from 'node:crypto';
import {existsSync, mkdirSync, readFileSync, renameSync, unlinkSync, writeFileSync} from 'node:fs';
import {join} from 'node:path';
import {Launch, openPath, openMini, project, root, win} from './runtime.mjs';

const host = '127.0.0.1';
const address = host + ':17829';
const panel = 'http://' + address;
const nonce = randomBytes(24).toString('hex');
const directory = join(root,'.zhixing-local');
const file = join(directory,'keys.json');
const fields = ['amap','llm','js','code','appid'];
const blank = Object.fromEntries(fields.map(k=>[k,'']));
const testing = process.argv.includes('--no-open');
let keys = {...blank};
let message = '准备就绪';
try {
  if(existsSync(file)) keys = {...blank,...JSON.parse(readFileSync(file,'utf8'))};
} catch {
  message = '本地配置读取失败，请先备份 .zhixing-local/keys.json 再重新填写。';
}
let task;
const state = {phase:'idle',message,target:'both',demo:!keys.amap,base:'',project};
const set = (phase,message)=>Object.assign(state,{phase,message});
const reveal = target=>{if(!testing) openPath(target);};

function save(values) {
  const next = {...keys};
  for (const name of fields) {
    const value = (values[name] ?? '').trim();
    if(value==='') continue;
    if(value==='-') {next[name]='';continue;}
    if (!(name==='appid' ? /^wx[a-f0-9]{16}$/ : /^[a-zA-Z0-9._-]{8,256}$/).test(value))
      throw Error(name==='appid'?'AppID 应为 wx 加 16 位小写十六进制字符。':'请只粘贴 Key 本身，不要包含空格、网址或说明。');
    next[name]=value;
  }
  if(Boolean(next.js)!==Boolean(next.code)) throw Error('高德 JS Key 和安全密钥请成对填写或移除。');
  mkdirSync(directory,{recursive:true,mode:0o700});
  const tmp = file+'.'+randomBytes(8).toString('hex');
  writeFileSync(tmp,JSON.stringify(next),{flag:'wx',mode:0o600});
  renameSync(tmp,file);
  keys=next;
}

async function getPort() {
  const socket = tcp();
  return new Promise((resolve,reject)=>{
    socket.once('error',err=>err.code==='EADDRINUSE'?socket.listen(0,host):reject(err));
    socket.once('listening',()=>{
      const port=socket.address().port;
      socket.close(()=>resolve(port));
    });
    socket.listen(8080,host);
  });
}

async function launch() {
  const current = task = new Launch(message=>set('building',message));
  set('building','正在检查端口…');
  try {
    const port = await getPort();
    state.base = 'http://'+host+':'+port;
    const {ended}=await current.start({...state,keys,port});
    if(!current.cancelled) {
      set('running',state.demo?'演示服务已启动':'真实服务已启动，请查询路线验证 Key');
      if(state.target!=='mini') reveal(state.base+'/web/index.html');
      if(state.target!=='web' && !testing) openMini(keys.appid);
    }
    await ended;
    set('idle','服务已停止');
  } catch(error) {
    if(current.cancelled) set('idle','服务已停止');
    else {
      const message=error instanceof SyntaxError?'下载内容异常，请检查网络后重试。':error.message;
      console.error(message);
      set('error',message);
      current.stop();
    }
  } finally {task=null;}
}

function action(body) {
  if(body.action==='stop') {
    if(task) {set('stopping','正在停止…');task.stop();}
    return;
  }
  if(body.action==='folder' && state.phase==='running' && state.target!=='web') return reveal(project);
  if(task) throw Error('请先停止当前服务。');
  if(body.action==='clear') {
    if(existsSync(file)) unlinkSync(file);
    keys={...blank};
    state.demo=true;
    set('idle','已清除启动器保存的配置');
    return;
  }
  if(body.action==='save') {
    save(body);
    state.demo=!keys.amap;
    set('idle','已在本机保存，启动时生效');
    return;
  }
  if(body.action!=='start'||!['web','mini','both'].includes(body.target)||typeof body.demo!=='boolean') throw Error('无效的启动选项');
  if(!body.demo&&!keys.amap) throw Error('请先在 Key 设置中保存高德 Web 服务 Key，或选择演示模式。');
  state.demo=body.demo;
  state.target=body.target;
  void launch();
}

const html = readFileSync(new URL('./index.html',import.meta.url),'utf8').replaceAll('NONCE',nonce);
const server = createServer(async(req,res)=>{
  res.setHeader('Cache-Control','no-store');
  res.setHeader('Referrer-Policy','no-referrer');
  res.setHeader('Content-Security-Policy',"default-src 'none'; script-src 'nonce-"+nonce+"'; style-src 'nonce-"+nonce+"'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'; base-uri 'none'");
  if(req.headers.host!==address) return res.writeHead(403).end();
  if(req.method==='GET'&&req.url==='/') return res.writeHead(200,{'Content-Type':'text/html;charset=utf-8'}).end(html);
  if(req.url!=='/control'||req.method!=='POST'||req.headers.origin!==panel||req.headers['x-launcher']!==nonce)
    return res.writeHead(403).end();
  res.setHeader('Content-Type','application/json');
  try {
    let raw='';
    for await (const part of req) {
      if(raw.length+part.length>4096) throw Error('请求过长');
      raw+=part;
    }
    const body=JSON.parse(raw);
    if(body.action!=='status') action(body);
    res.end(JSON.stringify({...state,saved:fields.filter(k=>keys[k])}));
  } catch(e) {
    res.writeHead(400).end(JSON.stringify({error:e instanceof SyntaxError?'请检查输入':e.message}));
  }
});
server.on('error',err=>{
  if(err.code==='EADDRINUSE') {
    console.log('面板端口已占用，请使用已打开的启动器。');
    process.exitCode=1;
    return;
  }
  console.error(err.message);process.exitCode=1;
});
server.listen(17829,host,()=>{
  console.log('交大智行启动面板 '+panel+'\n请保留此窗口，按 Ctrl+C 退出。');
  reveal(panel);
});
for(const signal of ['SIGINT','SIGTERM','SIGHUP',...(win?['SIGBREAK']:[])])
  process.on(signal,()=>{task?.stop();process.exit(0);});
