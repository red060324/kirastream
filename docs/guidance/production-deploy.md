# KiraStream v1.0 公网部署与正式发版运维指南

## 一、 公网一键部署 Go 后端 + Web 运营后台（自动 HTTPS）

任意一台 **2核 2G Linux 云服务器**（已安装 Docker Compose）即可承载数千人在线：

1. 将域名 `api.your-domain.com` 与 `admin.your-domain.com` 的 DNS `A` 记录解析到服务器公网 IP，并放行防火墙 `80 / 443` 端口。
2. 克隆仓库并填写环境变量：
   ```bash
   git clone https://github.com/red060324/kirastream.git && cd kirastream
   cp deploy/.env.example deploy/.env
   # 编辑 deploy/.env 填入你的域名与 KIRASTREAM_ADMIN_TOKEN
   ```
3. 一键启动（Caddy 自动签发并续期免费 Let's Encrypt HTTPS 证书，弹幕与同步数据原子落盘至 `api_data` 卷）：
   ```bash
   docker compose -f deploy/docker-compose.prod.yml --env-file deploy/.env up -d --build
   ```

## 二、 生成正式 Android 签名密钥（仅需做一次）

```bash
keytool -genkeypair -v \
  -keystore kirastream-release.jks \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -alias kirastream
```

> **安全铁律**：严禁将 `.jks` 文件提交到 Git！请妥善备份，以后每次升级新版都需同一把密钥签名。

## 三、 通过 GitHub Releases 自动编译并发布 v1.0 APK

1. 在 GitHub 仓库 **Settings -> Secrets and variables -> Actions** 中配置以下 Secrets：
   - `ANDROID_KEYSTORE_BASE64`：`base64 -i kirastream-release.jks | pbcopy`
   - `ANDROID_STORE_PASSWORD`：你的 Keystore 密码
   - `ANDROID_KEY_ALIAS`：`kirastream`
   - `ANDROID_KEY_PASSWORD`：你的 Key 密码
   - `KIRASTREAM_PROD_API_URL`：`https://api.your-domain.com/`
2. 推送版本标签即可自动触发 `.github/workflows/release-android.yml` 编译签名并创建公开下载页：
   ```bash
   git tag v1.0.0
   git push origin v1.0.0
   ```
3. 几分钟后打开 `https://github.com/red060324/kirastream/releases`，任何人点击下载 `KiraStream-v1.0.0-release.apk` 即可直接安装使用！
