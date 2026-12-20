# Android 列表与路由

基线 5bc5abd。核对 KiraAnimeGridCard、SharedTransitionLayout 与[原封面设计](../../20261218-catalog-transitions-and-cache/spec.md)。观察到标签间共用番剧 ID、整卡裁切与中途直角反馈，缺逐帧测量。

### navigation.poster
点击有封面的条目时，详情沿用列表图并进入对应番剧。
- 保留 | 有列表图且详情请求未返回 | 点击封面 | 立即显示原图
- 保留 | 无可用封面 | 点击条目 | 详情仍可打开
