# KiraStream Web 客户端（`@kirastream/web`）

零安装的浏览器番剧用户端，基于 **React 19 + TypeScript (Strict) + Vite 6 + `@kirastream/shared-types`** 构建，复用既有 Go 云端服务（`services/api`），严格遵守端云媒体直连与零服务端第三方流代理红线。

## 1. 五端定位切分

- **Web 端（`apps/web`）**：打开 URL 即用的公开番剧目录（热门与每日放送季度切换）、番剧详情（概览/选集/关联/懒加载角色）、关键词/`tag:` 检索与 AI 语义导视、浏览器合规放映室（本地视频文件 + 无防盗链 HTTPS MP4/WebM + 按需动态加载 `hls.js` 播放允许 CORS 的 `.m3u8`[Safari 优先原生 HLS] + 按需后端演示流）、全集/实时弹幕与 5 秒高能热力图、一起看房间协作（含原生受限源边界提示与本地跟播），以及默认纯本地 + 可选高熵 `ks_` ID 开启的跨端 CAS 进度同步。
- **Android / Desktop (Win & Mac) / iOS 原生端**：承接需要绕过浏览器 CORS/Forbidden Request Headers 的能力——Kazumi 规则抓源、洛雪 `.js` 音乐脚本与后台听歌、本地 `HTTP 206 Range` 流媒体代理、离线媒体下载、16MB 文件指纹与 GPU 着色器超分。
- **后台治理端（`apps/admin`）**：`X-Admin-Token` 鉴权运维、AC 屏蔽词热更新与 AI 索引重建（Web 用户端不含任何 Admin 入口）。

## 2. 本地开发与构建

```bash
# 安装依赖（仓库根目录）
npm install

# 启动本地开发服务（默认端口 5175，可配 VITE_API_BASE_URL 指向本地或远端 Go API）
VITE_API_BASE_URL=http://127.0.0.1:8080 npm --workspace=@kirastream/web run dev

# 类型检查、单元测试与生产打包
npm --workspace=@kirastream/web run typecheck
npm --workspace=@kirastream/web run test
npm --workspace=@kirastream/web run build
```

## 3. 容器构建与同域反向代理规范

### 独立镜像构建

```bash
# 同域反代部署（推荐，默认空 VITE_API_BASE_URL 走相对路径 /api/...）
docker build -f apps/web/Dockerfile -t kirastream-web:latest .

# 独立子域部署（显式传入 HTTPS API 基址）
docker build -f apps/web/Dockerfile \
  --build-arg VITE_API_BASE_URL=https://api.example.com \
  -t kirastream-web:latest .
```

### 同域反代关键配置（Nginx / Caddy）

若通过统一反代同时挂载 Web SPA 与 Go API（`api:8080`），必须落实以下四项配置：

1. **转发 `/api/` 与 `/healthz`**：确保健康检查命中 Go API 而非 SPA `try_files` 返回 HTML；
2. **WebSocket 超时 `>= 75s`**：Go `DanmakuHub`/`WatchPartyHub` 的 `wsPongWait = 60s`，反代须设置 `proxy_read_timeout 90s;` 并透传 `Upgrade` / `Connection`；
3. **覆写可信 `X-Forwarded-For` / `X-Real-IP`**：Go 后端全局挂载每 IP `IPRateLimiter(15, 30)`（按 `X-Forwarded-For` 首 IP 计桶），反代须覆写客户端真实 IP，防止全站共用反代容器单个限流桶；
4. **可选 `/api/v1/img/` 代理缓存**：对 Bangumi 封面回退路径开启短期只读缓存，进一步缓解大陆直连加速链失败时的后端并发压力。

```nginx
# 参考反代片段（不改动仓库共享 deploy/ 目录）
location = /healthz {
    proxy_pass http://api:8080;
}

location /api/ {
    proxy_pass http://api:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_read_timeout 90s;
}

location / {
    proxy_pass http://web:80;
}
```

## 4. L2 Playwright 浏览器 E2E 验证方案（按需本地复跑，不入 CI）

仓库 L1 刚性门禁由 `make pre-merge` + `npm --workspace=@kirastream/web run build` + `apps/admin/Dockerfile` 4 文件隔离 `npm ci --dry-run` 覆盖。如需在真实 Chromium / WebKit 浏览器核验真实 CSS `@media` 视口无横向溢出、真实 MSE/HLS 解码与端到端 WS 闭环，可按以下可复用方案本地执行：

1. **启动纯内存态本地 Go API**（独立端口 `18080`，零外部 DB/Redis 依赖）：
   ```bash
   (cd services/api && PORT=18080 go run ./cmd/server)
   ```
2. **构建并启动 Web Preview**（指向本地 Go API）：
   ```bash
   VITE_API_BASE_URL=http://127.0.0.1:18080 npm --workspace=@kirastream/web run build
   npm --workspace=@kirastream/web run preview -- --port 4175
   ```
3. **准备本地静态视频与 HLS Fixture**（规避中国大陆 `googleapis.com` 演示流超时）：
   - 准备任意短 MP4 文件（例如 `ffmpeg -f lavfi -i testsrc=duration=5:size=640x360:rate=24 -c:v libx264 -pix_fmt yuv420p sample.mp4`）与 CORS 兼容本地 `.m3u8` + `.ts` 切片。
4. **Playwright 验收用例清单**（分别在桌面 `1440x900` 与移动 `390x844` 视口下执行，全程监听 `pageerror` 为 0 且 `document.documentElement.scrollWidth <= window.innerWidth`）：
   - **目录与日历（S-4 / S-6）**：访问 `/` 切换排序/标签并翻页至末尾 -> 切至 `/calendar` 刷新深度链接并切换季度 -> 验证 4 个导航项全部可达、无音乐 Tab、访问 `/unknown-route` 显示 404 页；
   - **详情与搜索/AI（S-7 / S-8）**：进入 `/anime/:bgmId` 核对官方外链与 OP/ED/OST 原生端提示 -> 切至「角色」Tab 验证懒加载 -> 点标签跳转 `/search?q=tag:...` -> 切至「AI 导视」发起自然语言检索；
   - **放映室与弹幕（S-10 / S-11）**：进入 `/watch/:episodeId`，选择本地 `sample.mp4` 及本地 CORS `.m3u8` 播放（在 Network 面板核验首屏无 `hls-*.js` 加载，加载 `.m3u8` 时才按需请求 `hls-*.js`）-> 发送弹幕核验 Canvas 渲染与 WS 广播无重复 -> 点击 5 秒热力图跳转；
   - **一起看协作（S-13 / S-14）**：开两个浏览器 Context（模拟双用户），A 用本地 HTTP 测试流建房并复制 `/watch-party/:code`，B 打开分享链接加入 -> 互发聊天、验证远程 `seek`/`play`/`pause` 同步与刷新不毁房，最后显式点击「退出房间」；
   - **跨端进度同步（S-16）**：匿名播放后打开 `/sync` 验证仅展示本地记录且 Network 零 `/api/v1/sync/*` 请求 -> 一键生成 `ks_` 高熵 ID 开启云同步 -> 播放暂停后刷新核验云端历史与「继续观看」自动恢复进度 -> 解绑核验本地记录无丢失。
