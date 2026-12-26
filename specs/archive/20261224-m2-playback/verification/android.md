# 本机检查记录 · 2026-12-24

基线 39a4d88，Android 16 API 36 medium_phone 只读 AVD，Media3 1.5.1，本地 Debug 和 R8 Release。通过反向端口连接临时 HTTP 服务，测试 LX 脚本只返回本机地址，显式到期时间。输入为两条 180 秒静音传输夹具，各 2880044 字节，支持 Range，强 ETag，公开不可变，有效期 600 秒。无外部音乐，无录音，不能据此判断实际首响和残音。已关闭模拟器、反向端口、服务，移除隔离数据库。

- V-1、V-4、V-20 的原控制器回归在 A 位置 83000 ms、切换到等待中的曲目时未通过停止旧音频的断言。候选通过，详见 tests.txt 的 MusicServiceAndControllerTest。模拟器初次使用 A/B/A 队列、索引 2、42000 ms，冷开显示 00:42 和播放按钮。三入口切歌、换质及五平台脚本失效补充实测已于 2026-12-24 经用户授权在 AVD 闭环，见 [emulator-13checks.md](emulator-13checks.md)。
- V-5、V-6 的 release-paused.png 及 release-seek.png 为同曲从零附近跳至 33991 ms，系统缓冲 65500 ms，总长 180000 ms。另有 1.8 倍字体 Compose 测试覆盖 20/35/100 秒、无障碍调至 60 再归零、按下后换曲及越界处理。
- V-15、V-18 在 range.txt 中有 A 的 0–524287 预取和 524288–2880043 续读。应用点击下一首后采到 A 的 position=63 ms，buffered=62100 ms。记录只统计 HTTP Range，未测蜂窝流量和 TCP 开销。
- V-20 的 queue.txt 是 Release 再次执行 A/B/A 队列。点应用下一首到第二个 A，暂停并定位 41909 ms，强停重开，界面显示 00:41、320k、顺序和播放按钮。用户点击后会话为 41909 ms，连续两次 cmd media_session dispatch next 分别得到 A 和 B，position 均为 0。另一次从 B 的 960 ms 系统暂停后 dispatch play 得到 966 ms。
- V-20.c 的 restart.txt、release-restart.png 记录 B 从 33991 推进至 46002 ms 后未暂停直接强停，重开仍为 B 且暂停，00:44。首次 Debug 轮次 B 的索引为 1，保存 20101 ms，约第 21 秒强停后恢复 00:20。
- V-24、V-26 在 Debug 进入网易云发现，显示 18 张卡，首张详情可见 24 首。仅走公开目录，不播放、不据此推断完整性。237 首顺序、只读、复制和刷新用 MockEngine 与 Room 验证。
- 2026-12-24 补充轮次（见 [emulator-13checks.md](emulator-13checks.md)）：经用户明确确认以本地 Android 16 AVD + 受控 HTTP 正弦波音频夹具/公开网易云歌单作为本轮 13 项补充验收环境（不测实体机外放残音与物理 SIM 蜂窝网），逐项完成 V-1.a、V-4.a、V-7.a、V-8.a、V-10.a、V-12.a、V-14.a、V-14.b、V-16.b、V-18.a、V-18.b、V-20.b、V-24.b 全部 13 项实测并均通过；同时另在 R8 Release 包用推荐仓库 `星海音乐源` 复验真实网易云曲目首响（0.89–1.21 s）、离线下载飞行模式播放与强杀断点恢复。测试结束后已关闭模拟器、移除反向端口并清理测试夹具。
