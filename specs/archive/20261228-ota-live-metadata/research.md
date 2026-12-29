# Android 更新信息独立生效的现状与约束

Kind: architecture
Risk: high
Branch: chore/ota-live-metadata
Base: 335e0accdf077717c3e8a804770c81d6bdd72eab

|来源 ID|性质|原话或约束|出处|
|---|---|---|---|
|U-1|目标|ok，那你把这几个问题全干了好吗|2026-12-28 会话。上文助手列出的“Android OTA 与 API 容器解耦”限定本项指代，具体方案待确认|
|U-2|目标|各个端的开发部署流程是怎么规划设计的？互不影响吗？耦合性强吗|同一会话中用户要求检查端间影响|
|F-1|现状|现有 Android 客户端按固定路径拉版本并处理直链和历史页面，公开响应有四个字符串字段|E-1 E-2 E-3 E-6|
|F-2|现状|发布前核验 APK，服务端保留版本检查、互斥、健康检查与失败恢复，发布跟随后端部署顺序|E-4 E-6 E-7 E-8|

## 现场与可推翻的解释

Android 已有独立版本号，更新提示仍与 API 进程生命周期绑定。仅修改发布说明或版本时也会进入同一个写入流程。历史 edd62d0 解决了 Windows 导入兼容，ECS 执行端仍使用 POSIX 文件锁。此次没有生产故障率或中断时长数据。

如果只有 API 镜像变更才需重建，使用同一镜像和正常回读时应观察到零次 Compose。以合成旧版本 1.5.11 调用基线 apply，替换文件、容器命令与 HTTP，成功路径调用一次强制重建，第一次调用抛错后又为恢复调用一次。[脚本和输出](evidence/baseline.txt)还覆盖新旧下载地址的互换反例。

|证据 ID|类型|位置|版本或环境|输入与操作|实际观察|
|---|---|---|---|---|---|
|E-1|源码|services/api/cmd/server/main.go#L282-L285|Base|追踪路由注册|版本与地址从环境注入处理器|
|E-2|源码|services/api/internal/transport/health.go#L17-L49|Base|检查注册与请求分界|闭包固定说明，GET 返回四项，最低版本 0.1.0，其他方法 405|
|E-3|源码|apps/android/app/src/main/java/io/github/red060324/kirastream/data/update/AppUpdater.kt#L64-L90|Base|查当前消费方|读取版本和说明，优先 downloadUrl，兼容 releaseUrl|
|E-4|源码|.agents/scripts/ota.py#L32-L117|Base|核对输入、写入与恢复|对旧环境校验、替换，强制重建 api，再探测健康及版本，失败恢复|
|E-5|源码|deploy/docker-compose.ecs.yml#L57-L76|Base|检查 API 配置边界|env_file 和 /data 卷存在，当前没有外置版本目录输入|
|E-6|实验|evidence/baseline.txt|macOS / Base|模拟正常与失败，再跑基线五测|成功 1 写 1 重建，失败 2 写 2 重建，校验及恢复测试通过|
|E-7|源码|.github/workflows/release-android.yml#L98-L117|Base|混合变更顺序|后端变更时先等对应 ECS 结果|
|E-8|源码|.github/workflows/release-android.yml#L152-L184|Base|核对公开后的执行顺序|发布、验证公开附件、同步 OTA、远端健康复核|
|E-9|外部|https://docs.docker.com/engine/storage/bind-mounts/|2026-12-28|核对容器读写权限|目录绑定可对容器设只读，宿主路径权限仍需单独验证|

|结论 ID|确认程度|结论|证据 ID|反证或下一步|影响决策|
|---|---|---|---|---|---|
|R-1|已验证|当前更新入口在成功与恢复路径均可触发强制重建|E-1 E-2 E-4 E-5 E-6|隔离环境比较同一容器 ID 和连续请求|是|
|R-2|已验证|只改变写入方无法使既有常驻处理器读到新值，保留消费协议和两种历史下载格式是兼容约束|E-1 E-2 E-3 E-6|核对同一处理器的两次响应和旧包地址|是|
|R-3|已验证|公开产物、后端依赖和故障恢复已有独立校验点|E-4 E-6 E-7 E-8|保留错误证书和健康失败反例|是|
|R-4|未知|实际主机可用的挂载权限、换代中断与老镜像兼容范围|E-5 E-9|隔离同构环境实测，未确认不得切生产|否|

## 可选方向与剩余边界

单改重建参数会留下当前进程里的旧值。可比较只读目录中的完整快照和独立元数据服务。前者能复用现有写入端和 [Docker 目录挂载](https://docs.docker.com/engine/storage/bind-mounts/)，需验证替换、重启与冷启动恢复。后者另增网络、权限和运维依赖。将 API 升级、更新信息切换与旧程序恢复分开看待。

本次只记录问题和证据。生产环境、凭据、分支保护与实际发版均保持原状。
