# KiraStream Brand Icons (Single Source of Truth)

本目录存放 KiraStream 全平台统一的图标矢量母版（设计方向：**一体星核 · 晴空霜白**），由 [sync_brand_icons.py](sync_brand_icons.py) 确定性同步到五端平台壳。

## 源文件

| 文件 | 用途 | 规格 |
| :--- | :--- | :--- |
| `kira-icon.svg` | 全端彩色满幅母版（无圆角、无阴影） | `1024×1024`，匹配 `72/108` 可视比例 |
| `kira-icon-foreground.svg` | Android Adaptive 前景透明矢量 | `108×108`，核心图形严格在中心 `66×66` 安全圆内 |
| `kira-icon-monochrome.svg` | Android 13+ Material You / 单色模板矢量 | `108×108`，纯单色 `evenodd` 闭合路径 |

## 配色规范（晴空霜白）

- **背景渐变**：`#FFFFFF` → `#EAF2FF`
- **主标上流（钴晴蓝）**：`#124BC4` → `#1D75E6`
- **主标下流（晴空青）**：`#2894F2` → `#43BEF8`

## 一键同步多端

修改 `packages/brand/sync_brand_icons.py` 中的母版定义后，在仓库根目录运行：

```bash
make sync-icons
```

同步范围：
1. **Android**：`apps/android/app/src/main/res/`（`VectorDrawable` Adaptive 三层含 `<monochrome>` + `mdpi~xxxhdpi` 兼容位图）
2. **Desktop (Electron)**：`apps/desktop/public/favicon.svg`、`apps/desktop/resources/{icon.png,icon.icns,icon.ico}`
3. **Admin (Web)**：`apps/admin/public/favicon.svg`
4. **iOS / Web 预留交付件**：`packages/brand/exports/ios/AppIcon-1024.png`（无 Alpha RGB）、`packages/brand/exports/web/{favicon.svg,apple-touch-icon.png,icon-192.png,icon-512.png}`
