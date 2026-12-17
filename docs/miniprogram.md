# 微信小程序启动指南

## 双击启动

打开仓库根目录的 `一键启动.bat`（Windows）或 `一键启动.command`（macOS），选择「微信小程序」。首次使用可直接点「一键启动」体验演示。需要真实路线时先在「Key 设置」填入并保存高德 Web 服务 Key。在微信开发者工具导入 `release/launcher/mp-weixin`，选择测试号或自己的 AppID。详见[启动面板说明](../README.md)。

## 路线比较与双人会合

首页默认使用公交地铁。点击「多方式」可切换为三种路线对比。点击首页「双人会合」打开会合表单。

[功能说明](../README.md#路线比较与双人会合)

## 手动运行

安装 Node.js 24 和微信开发者工具。在终端一按[手动启动后端](release.md#手动启动后端)选择演示或真实服务。如果已启动同模式网页，直接复用其后端。

### 编译小程序

在仓库根目录打开终端二。下面按演示模式构建。使用真实服务时将 `VITE_DEMO_MODE` 的值改为 `0`。切换模式或修改服务地址后必须重新构建。密钥只放后端，不写入前端环境变量。

macOS / Linux

```sh
cd frontend
npm ci
VITE_DEMO_MODE=1 VITE_API_BASE_URL=http://127.0.0.1:8080 npm run build:mp-weixin
```

Windows PowerShell

```powershell
Set-Location frontend
npm.cmd ci
$env:VITE_DEMO_MODE = '1'
$env:VITE_API_BASE_URL = 'http://127.0.0.1:8080'
npm.cmd run build:mp-weixin
```

### 导入与检查

1. 在微信开发者工具导入仓库下的 **`frontend/dist/build/mp-weixin`**，目录内应有 `app.json` 和 `project.config.json`。选择可用测试号或自己的 AppID，选择「不使用云服务」。
2. 仅本机模拟器调试 HTTP 时，在「详情 → 本地设置」允许本地调试请求，点击「编译」。服务设置选默认服务。
3. 点击空白起点框，应看到 6 个可选地点。点选体育馆，输入并选中天府广场，点击「现在」和「查询路线」。演示模式应有两条经东门的示例方案。切换方案并检查分段、复制和地图。
4. 进入「自然语言问路」，输入“从综合楼去天府广场，少走路”，再发“改去春熙路”。演示模式使用预设城市段，实时公交和双人会合需要真实服务。

## 排查连接

- 在电脑打开[服务状态](http://127.0.0.1:8080/api/service-availability)。打不开时检查后端终端和端口。演示模式应显示 `demo=true`。
- 若只看到固定示例，核对后端启动参数和小程序构建模式。切换后重新编译，必要时重新选择 AppID。默认 HTTP 服务可读取后端配置，应用内个人 Key 入口需要[受信 HTTPS](release.md#在应用内输入个人-key)。
- 手机的 `127.0.0.1` 指向手机自己。局域网调试用电脑的内网地址，在可信网络下配置后端监听地址，并重新构建。体验版使用已登记的 HTTPS 服务域名和真实 AppID，见[部署指南](release.md#制品)。
- 语音输入需允许微信使用麦克风。发布时将后端 HTTPS 域名加入 `request` 和 `uploadFile` 合法域名，并在隐私保护指引中说明录音用途和 DeepSeek 转写。
- 结束时在终端一按 Ctrl+C。保留小程序构建目录，下一次启动同一模式只需重新运行后端并编译小程序。
