# 五平台公开目录只读探测与截图观察记录（脱敏样本）

- 观察日期：2026-12-26
- 探测环境：开发机 macOS 实网只读 HTTP 请求（对照环境，非用户手机现场）
- 探测关键词：`王力宏 落叶归根`（脱敏汇总，无凭据、无完整第三方音频直链）
- 复现方法：按仓内五平台公开目录接口路径（`WyCatalogPlatform.kt` / `TxCatalogPlatform.kt` / `KwCatalogPlatform.kt` / `KgCatalogPlatform.kt` / `MgCatalogPlatform.kt`）发起只读搜索与网易云歌曲详情探测。

## 1. 「王力宏 落叶归根」五平台目录观察

|平台|公开搜索接口路径|录音室原版可用性|时长字段观察|
|---|---|---|---|
|网易云 (`wy`)|`music.163.com/api/cloudsearch/pc` + `/api/song/detail` + 匿名试取|原版条目 `25642946`（《落叶归根》，专辑《改变自己》）`st = -200`（无版权下架）；搜索首位 `25642234`（Live 版）`fee = 1`，匿名取链返回 `code = -110, url = NONE`|313.9s（原版）/ 328s（Live）|
|QQ 音乐 (`tx`)|`u.y.qq.com/cgi-bin/musicu.fcg`（`DoSearchForQQMusicDesktop`）|命中录音室原版 `003qRkRB0VMFkU`（专辑《改变自己》）|313s（313,000 ms）|
|酷我 (`kw`)|`search.kuwo.cn/r.s`（`ft=music`）|命中录音室原版 `271353`（专辑《改变自己》）|313s（313,000 ms）|
|酷狗 (`kg`)|`songsearch.kugou.com/song_search_v2`|命中录音室原版 `53ED688E...`（专辑《改变自己》）|313s（313,000 ms）|
|咪咕 (`mg`)|`pd.musicapp.migu.cn/MIGUM3.0/v1.0/content/search_all.do`|命中录音室原版 `6005970TAYX`（专辑《改变自己》）|`search_all.do` 响应无 `duration` 字段，解析结果为 `0L`|

## 2. 网易云两阶段歌词滚动对照观察

基于用户本会话上传的两张网易云音乐播放页歌词截图（歌曲《我怀念的》，非私有日志/无凭据）：
1. **滑动进行中（截图 2，`uploaded_media_1_1798233786377.jpg`）**：
   - 视口居中位置无任何阴影底框或描边容器；
   - 仅在中心行位置横向呈现一条极细极淡的水平参考线，左侧显示对准句时间戳（`00:39`），右侧显示播放三角图标（`▶`）。
2. **滑动停驻预选态（截图 1，`uploaded_media_0_1798233786377.jpg`）**：
   - 当滚动停下预选到某一句时，在居中行区域淡入柔和低透明度浅色底条（无明显生硬描边，高度紧凑贴合预选句、水平宽度较全屏更克制），左右两侧继续保持时间戳与播放三角按钮。
