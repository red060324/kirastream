# 自建独立 GitHub 规则仓库指南（方案 A + 自动生成 `index.json`）

本指南帮助你搭建属于自己的 Kazumi 兼容规则仓库（例如 `https://github.com/red060324/kirastream-rules`），并在 KiraStream App 中享受 **多镜像自动容灾（`gh-proxy.org` → `ghfast.top` → `direct`）** 加速拉取。

---

## 1. 仓库目录结构

新建一个公开 GitHub 仓库（如 `kirastream-rules`），采用极简平铺结构：

```text
kirastream-rules/
├── .github/
│   └── workflows/
│       └── build-index.yml     # 每次 push 自动校验 JSON 并生成 index.json
├── scripts/
│   └── generate_index.mjs      # 零依赖 Node.js 索引生成脚本
├── index.json                  # 自动生成，无需手动编辑
└── ExampleRule.json            # 你的单条规则 JSON（与文件名同名）
```

---

## 2. 自动生成脚本：`scripts/generate_index.mjs`

```javascript
import fs from "node:fs";
import path from "node:path";

const ROOT = process.cwd();
const IGNORE = new Set(["index.json", "package.json", "package-lock.json"]);

const files = fs
  .readdirSync(ROOT)
  .filter((f) => f.endsWith(".json") && !IGNORE.has(f))
  .sort((a, b) => a.localeCompare(b));

const index = [];
for (const file of files) {
  const fullPath = path.join(ROOT, file);
  const raw = fs.readFileSync(fullPath, "utf8");
  const rule = JSON.parse(raw);

  const expectedName = path.basename(file, ".json");
  if (!rule.name || rule.name !== expectedName) {
    throw new Error(`${file}: "name" (${rule.name}) must match filename (${expectedName})`);
  }
  if (!rule.baseURL) {
    throw new Error(`${file}: missing required field "baseURL"`);
  }

  const stat = fs.statSync(fullPath);
  index.push({
    name: rule.name,
    version: String(rule.version || "1.0"),
    useNativePlayer: rule.useNativePlayer !== false,
    author: String(rule.author || ""),
    lastUpdate: Math.floor(stat.mtimeMs),
  });
}

fs.writeFileSync(path.join(ROOT, "index.json"), JSON.stringify(index, null, 2) + "\n", "utf8");
console.log(`Generated index.json with ${index.length} rules.`);
```

---

## 3. GitHub Actions 流水线：`.github/workflows/build-index.yml`

```yaml
name: Build Rules Index

on:
  push:
    branches: [main]
    paths:
      - "*.json"
      - "!index.json"
  workflow_dispatch:

permissions:
  contents: write

jobs:
  generate:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with:
          node-version: "22"
      - name: Validate rules & generate index.json
        run: node scripts/generate_index.mjs
      - name: Commit updated index.json
        run: |
          git config user.name "github-actions[bot]"
          git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
          git add index.json
          git diff --cached --quiet || git commit -m "chore: update rules index.json"
          git push
```

---

## 4. 在 KiraStream App 中接入

1. 在 App 中打开 **「我的 → 规则管理」**；
2. 填入你的仓库索引地址：
   `https://raw.githubusercontent.com/<你的用户名>/<你的规则仓库名>/main/index.json`
3. 保持 **「规则仓库镜像加速」** 开启：App 会自动按 `gh-proxy.org` → `ghfast.top` → `直连` 的顺序容灾拉取，即使单个公共加速站临时不可用也能无感切换。

---

## 5. 音乐推荐音源仓库（`music/index.json`）

自 `v1.7.0` 起，同一个自托管仓库可并行提供洛雪 v2 `.js` 音乐音源推荐索引：

```text
kirastream-rules/
├── index.json                  # 番剧规则索引
└── music/
    ├── index.json              # 音乐音源标准 JSON 数组索引
    └── sources/
        └── example.js          # 洛雪 v2 音源脚本
```

1. App **「音乐 → 音源配置 → 推荐音源仓库」** 默认指向：
   `https://raw.githubusercontent.com/red060324/kirastream-rules/main/music/index.json`
2. 索引条目需包含 `id`、`name`、`version`、`url`（相对路径或 `https://` 链接）、`author`、`description`、`platforms` 与原始脚本字节的 64 位十六进制 `sha256`（可用 `shasum -a 256` 生成）。
3. 镜像加速默认关闭；开启镜像或使用默认仓库下载 `.js` 时，客户端会强制校验响应原始字节的 `sha256` 防篡改。
