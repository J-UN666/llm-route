import {spawn, spawnSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {createReadStream, existsSync, mkdirSync, mkdtempSync, readFileSync, renameSync, rmSync, writeFileSync, copyFileSync} from 'node:fs';
import {join, resolve, dirname} from 'node:path';
import {fileURLToPath} from 'node:url';
import {setTimeout as delay} from 'node:timers/promises';

export const root = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
export const work = join(root, 'release', 'launcher');
export const project = join(work, 'mp-weixin');
export const win = process.platform === 'win32';
const executable = win ? 'java.exe' : 'java';
const frontend = join(root, 'frontend');
const localJdk = join(work, 'jdk');
const mac = process.platform === 'darwin';
const javaPath = home => join(home, 'bin', executable);
mkdirSync(work, {recursive:true, mode:0o700});

export function findJava() {
  const homes = [process.env.JAVA_HOME, localJdk,
    '/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home',
    '/usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home'];
  if (mac) homes.push(spawnSync('/usr/libexec/java_home', ['-v','21'], {encoding:'utf8'}).stdout?.trim());
  const pathJava = spawnSync(executable, ['-XshowSettings:properties','-version'], {encoding:'utf8'});
  homes.push(pathJava.stderr?.match(/java\.home = (.+)/)?.[1]?.trim());
  for (const home of homes.filter(Boolean)) {
    if (!existsSync(join(home,'bin',win?'javac.exe':'javac'))) continue;
    const version = spawnSync(javaPath(home), ['-version'], {encoding:'utf8'}).stderr || '';
    if (/version "21[."]/.test(version)) return home;
  }
}

export function openPath(target) {
  const cmd = win ? 'rundll32.exe' : mac ? 'open' : 'xdg-open';
  const args = win ? ['url.dll,FileProtocolHandler',target] : [target];
  const child = spawn(cmd,args,{stdio:'ignore',detached:true,windowsHide:true});
  child.on('error',()=>console.log('请手动打开',target));
  child.unref();
}

export function openMini(appid) {
  const cli = mac ? '/Applications/wechatwebdevtools.app/Contents/MacOS/cli'
    : [process.env.ProgramFiles, process.env['ProgramFiles(x86)'],process.env.LOCALAPPDATA]
      .filter(Boolean).map(dir=>join(dir,'Tencent','微信web开发者工具','cli.bat')).find(existsSync);
  if (!cli || !existsSync(cli) || !appid) {
    openPath(project);
    if(mac && existsSync('/Applications/wechatwebdevtools.app')) openPath('/Applications/wechatwebdevtools.app');
    if(win && cli) {
      const app = join(dirname(cli),'微信开发者工具.exe');
      if(existsSync(app)) openPath(app);
    }
    return;
  }
  const child = win
    ? spawn('cmd.exe',['/d','/c','cli.bat open --project "%ZX_PROJECT%"'],{
      cwd:dirname(cli),windowsVerbatimArguments:true,env:{...process.env,ZX_PROJECT:project},windowsHide:true,stdio:'ignore'})
    : spawn(cli,['open','--project',project],{stdio:'ignore'});
  child.on('error',()=>openPath(project));
  child.on('exit',code=>{if(code) openPath(project);});
  child.unref();
}

export function terminate(child) {
  if (!child?.pid || child.exitCode !== null || child.signalCode) return;
  if (win) spawnSync('taskkill',['/PID',String(child.pid),'/T','/F'],{windowsHide:true,stdio:'ignore'});
  else {
    try { process.kill(-child.pid,'SIGTERM'); } catch { child.kill(); }
  }
}

export class Launch {
  constructor(report) { this.report = report; }
  stop() { this.cancelled = true; terminate(this.child); }
  check() { if (this.cancelled) throw Error('已停止'); }

  run(cmd,args,cwd,env,help,server=false) {
    this.check();
    const child = this.child = spawn(cmd,args,{cwd,env,stdio:['ignore','pipe','pipe'],detached:!win,windowsHide:true});
    for (const stream of [child.stdout,child.stderr]) stream.on('data',buf=>{
      // 运行服务时不转发输出，避免第三方错误内容出现在启动面板。
      if(!server) process.stdout.write(buf);
    });
    return new Promise((ok,fail)=>{
      child.once('error',()=>fail(Error(help)));
      child.once('close',code=>code===0 ? ok() : fail(Error(help)));
    });
  }

  async installJava() {
    this.report('正在下载并校验 Temurin JDK 21，首次运行可能需要几分钟…');
    const arch = {arm64:'aarch64',x64:'x64'}[process.arch];
    if (!arch) throw Error('请先手动安装 JDK 21。');
    const os = win?'windows':mac?'mac':'linux';
    const dir = mkdtempSync(join(work,'java-'));
    try {
      return await this.fetchJava(dir, arch, os);
    } finally {
      rmSync(dir,{recursive:true,force:true,maxRetries:3});
    }
  }

  async fetchJava(dir, arch, os) {
    const download = (url,file)=>this.run(win?'curl.exe':'curl',
      ['--proto','=https','-fsSL','--retry','2','-o',file,url],dir,process.env,'下载失败，请检查网络或手动安装 JDK 21。');
    await download('https://api.adoptium.net/v3/assets/latest/21/hotspot?image_type=jdk&architecture='+arch+'&os='+os,'info.json');
    const pkg = JSON.parse(readFileSync(join(dir,'info.json')))[0]?.binary?.package;
    if (!pkg?.link?.startsWith('https://') || !/^[a-f0-9]{64}$/.test(pkg.checksum)) throw Error('未找到适配的 JDK 21，请手动安装。');
    await download(pkg.link,'archive');
    const hash = createHash('sha256');
    for await (const part of createReadStream(join(dir,'archive'))) hash.update(part);
    if(hash.digest('hex')!==pkg.checksum) throw Error('JDK 校验失败，请重试。');
    mkdirSync(join(dir,'extract'));
    await this.run(win?'tar.exe':'tar',['-xf','archive','-C','extract','--strip-components','1'],dir,process.env,'解压 JDK 失败，请手动安装 JDK 21。');
    const home = join(dir,'extract',mac?'Contents/Home':'');
    if (!existsSync(javaPath(home))) throw Error('找不到 Java，请安装 JDK 21。');
    renameSync(home,localJdk);
    return localJdk;
  }

  async buildMini(base,demo,appid,env) {
    const npm = (args,options=env)=>this.run(win?'cmd.exe':'npm',win?['/d','/c','npm.cmd',...args]:args,
      frontend,options,'小程序构建失败，请查看终端中的 npm 提示。');
    const stamp = join(work,'npm-version');
    const key = createHash('sha256').update(process.version).update(readFileSync(join(frontend,'package-lock.json'))).digest('hex');
    if (!existsSync(join(frontend,'node_modules','.bin',win?'uni.cmd':'uni')) ||
        !existsSync(stamp) || readFileSync(stamp,'utf8')!==key) {
      this.report('正在安装小程序锁定依赖…');
      await npm(['ci','--prefer-offline','--no-audit','--no-fund']);
      writeFileSync(stamp,key);
    }
    this.report('正在编译微信小程序…');
    await npm(['run','build:mp-weixin'],{...env,UNI_OUTPUT_DIR:project,VITE_API_BASE_URL:base,
      VITE_DEMO_MODE:demo?'1':'0',VITE_RELEASE_CHANNEL:'local'});
    const config = join(project,'project.config.json');
    if (appid) writeFileSync(config,JSON.stringify({...JSON.parse(readFileSync(config)),appid},null,2));
    if (!existsSync(join(project,'app.json')) || !readFileSync(join(project,'services/api.js'),'utf8').includes(base)) throw Error('小程序未生成，请重新构建。');
  }

  async start({target,demo,keys,base,port}) {
    this.report('正在检查 Java 运行环境…');
    const home = findJava() || await this.installJava();
    const env = {...process.env,JAVA_HOME:home};
    this.report('正在构建后端和网页，首次运行将下载 Maven 依赖…');
    const args = ['-B','-ntp','-f','backend/pom.xml','-DskipTests','package'];
    await this.run(win?'cmd.exe':'sh',win?['/d','/c','backend\\mvnw.cmd',...args]:['backend/mvnw',...args],
      root,env,'后端构建失败，请检查网络、JDK 21 和终端中的 Maven 提示。');
    if(target!=='web') await this.buildMini(base,demo,keys.appid,env);
    this.check();
    this.report('正在启动本地服务和会话数据库…');
    const jar = join(work,'backend.jar');
    copyFileSync(join(root,'backend/target/llm-route-backend.jar'),jar);
    const runtime = {CAMPUS_DATA_ROOT:root,SERVER_ADDRESS:'127.0.0.1',SERVER_PORT:String(port),ASSISTANT_TOOL_CHECK_ENABLED:'false'};
    for(const name of ['PATH','HOME','USERPROFILE','SystemRoot','TMP','TEMP','LANG']) if(env[name]) runtime[name]=env[name];
    if(process.env.ZHIXING_CONVERSATION_DB_PATH) runtime.ZHIXING_CONVERSATION_DB_PATH=process.env.ZHIXING_CONVERSATION_DB_PATH;
    if(!demo) Object.assign(runtime,{AMAP_WEB_SERVICE_KEY:keys.amap,AMAP_JS_KEY:keys.js,
      AMAP_JS_SECURITY_CODE:keys.code,LLM_API_KEY:keys.llm,LLM_MODEL:'deepseek-flash',LLM_BASE_URL:'https://api.deepseek.com'});
    const ended = this.run(javaPath(home),['-jar',jar,'--spring.profiles.active='+(demo?'demo':'production')],
      work,runtime,'启动失败，请检查端口占用或关闭其他正在使用本地数据库的实例。',true);
    let exited = false;
    ended.then(()=>{exited=true;},()=>{exited=true;});
    for(let i=0;i<90;i++) {
      this.check();
      if(exited) {await ended; throw Error('服务已退出');}
      try {
        const response = await fetch(base+'/api/service-availability',{signal:AbortSignal.timeout(1200)});
        const state = await response.json();
        if(state.demo===demo && (demo || state.routingConfigured)) {
          const ready = await fetch(base+'/actuator/health/journeys',{signal:AbortSignal.timeout(1200)});
          if(ready.ok) return {ended};
        }
      } catch {}
      await delay(600);
    }
    throw Error('等待服务超时，请关闭其他交大智行实例后重试。');
  }
}
