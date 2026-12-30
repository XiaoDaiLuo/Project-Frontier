# 拓境工业 @VERSION@ · 专用服务端

| 对应项目 | 版本或文件 |
| --- | --- |
| 专服和配套客户端 | @VERSION@ |
| Minecraft Java 版 | 1.21.1 |
| NeoForge | 21.1.268 |
| Java | 64 位 Java 21 |
| 核心 | `mods/frontier-@VERSION@.jar` |

**首测请使用空目录和新世界。** 让玩家用 CurseForge 或 Prism Launcher 单独导入配套的 `ProjectFrontier-Client-CurseForge-@VERSION@.zip`。合成终端需要双方至少使用 1.2.3。此次修复只改客户端鼠标与按键，服主无需为此重建世界。版本、存档兼容范围和已知限制见包内的 `docs/1.2首测说明.md`。保留原服务器与原存档。如需验证旧档，先正常停服并做完整备份，仅在独立目录使用副本。切勿覆盖原服、混装核心或用旧版打开首测保存过的世界。

## 开服前核对

把配套客户端的 ZIP 发给玩家，服务端包留在主机上。先用独立目录开服，确认玩家能正常登录再开放测试。默认每位成员可认领 204,800 个区块，团队按成员相加，封顶 819,200。强制加载另计，仍为每人 9 个、每队最多 36 个。把输电两端的机器、端子和各个塔基认领到同一队。只被架空线跨过的空区块无需认领。

如果沿用已有配置，先正常停服并完整备份。在 `config/ftbchunks-world.snbt` 的 `claiming` 中核对 `max_claimed_chunks: 204800`、`hard_team_claim_limit: 819200` 和 `party_limit_mode: "sum"`。如果 `<世界目录>/serverconfig/ftbchunks-world.snbt` 存在，该文件优先，请同步核对。重启并让成员重新上线后查看地图额度。保留原有的白名单、权限和 `server.properties`。

## 第一次开服

团队成员完成 D01 后可以用个人合成终端。团队同时完成 D01、M1 后，成员在主世界使用公仓合成需要「取包」权限。存回公仓另需「存入」权限。

新服默认使用**生存模式、和平难度**。想更改难度，可在开服前编辑 `server.properties` 中的 `difficulty=peaceful`，将值改成 `easy`、`normal` 或 `hard`。升级已有服务器时保留自己的配置。

1. 将整个 ZIP 解压到**独立的空目录**，保留其中的 `mods`、`config`、`defaultconfigs` 及启动器文件。建议路径简短。请勿与已有整合包共用目录。
2. 准备 **64 位 Java 21** 和稳定的互联网连接。已有 Java 21 可直接用，启动器不修改系统环境、路由或防火墙。机器装有多个 Java 时，可在当前终端指定 `FRONTIER_JAVA` 为 Java 21 可执行文件的完整路径。
3. 请服主本人阅读 [Minecraft EULA](https://www.minecraft.net/en-us/eula)。@EULA@ 若不同意，请勿开服。
4. Windows 双击 **start.bat**。Linux、macOS 在终端执行 **sh start.sh**。首次会下载并校验 NeoForge 安装器、官方服务端、库和公共模组，再调用官方安装器。首次安装清单中需要下载 @DOWNLOADS@ 项，约 @MIB@ MiB，另需空间解包和创建世界。不要手动替换游戏核心。网络中断后重试会复用已校验文件。
5. 控制台出现 `Done` 后输入 `whitelist add 玩家名`，给每名玩家各执行一次，包括服主自己。控制台命令不用斜杠。玩家应通过正版账户验证。只给确实需要管理权限的人授予 OP。
6. 同机可连 `localhost`，局域网使用服务器的局域网地址。默认游戏端口是 TCP 25565。首次本机验证不需要公网地址。完成后在控制台输入 `stop` 并等待进程结束。

服务器没有预装测试世界、测试账号或管理员。默认启用正版验证、白名单与存档同步写入，关闭 PVP、RCON、查询接口和命令方块。喷气装备需要允许飞行。出生点周围可自行认领。玩家数上限 12 是可调配置，实际容量请用实测决定。

## 多人终局的选址和维护

- 先组队再认领。把中控台的 X、Z 坐标填入「天穹工程」，点「就近对齐」可以把边界收进 5 × 5 个区块。原地建造也可以，最多覆盖 6 × 6 个区块。全部建筑位置和接线都应在同队领地内。只认领中控所在区块会使检查失败。
- 默认每人可强载 9 个区块，团队合计不超过 36 个。独自经营时留在中控附近，让玩家加载工地，强载留给远端供料站。自动施工需要一名能施工的队员在中控 112 格内。区块未全部模拟时暂停工作。所有人离线后团队强载暂停。查看远景不会激活机器。
- 并网后，分厂受电器独立于主厂加载。点中控「受电」页的「定位」查看南侧电口坐标。请让原登记人妥善保留飞行记录，解散队伍或拆除前给存档做备份。团队移交和设备重签请看包内玩家指南。

## 维护命令

| Windows | Linux / macOS | 功能 |
| --- | --- | --- |
| `start.bat --version` | `sh start.sh --version` | 仅显示版本，不下载、不安装、不开服 |
| `start.bat --install` | `sh start.sh --install` | 下载与安装，不进入游戏服务 |
| `start.bat --verify` | `sh start.sh --verify` | 核验 @COUNT@ 项锁定文件与启动文件，不下载依赖。启动器会打开或创建目录锁 .frontier.lock |
| `start.bat --repair` | `sh start.sh --repair` | 核验依赖并重新运行官方安装器 |
| `start.bat --backup` | `sh start.sh --backup` | 停服后创建带时间的备份，写完再次读回校验 |

请先停服再核验、修复或备份。锁文件留在目录内属于正常现象，运行中的进程退出时会释放锁。无需手动删除。

清单 `DEPENDENCIES.tsv` 列出路径、SHA-256、大小和来源。启动器使用内嵌副本。已有文件与清单不一致时，会报告路径并停止，保留原文件。确认后把冲突文件移到其他目录再执行安装。若是本包原创的 `mods/frontier-@VERSION@.jar` 缺少或损坏，请从配套的原 ZIP 恢复。发现其他版本的拓境核心时，先把旧文件移出实例。校验范围不含其他自加模组、可改配置、存档以及安装器临时生成的全部中间文件。

备份含世界、配置、名单和 JVM 参数，不含可重新下载的外部模组与库。可在 `backups` 下找到。**还原前先停服并备份当前目录**，把旧世界移到别处，再将备份解压到同版本的干净服务端目录。切勿把两个世界的区域文件直接合并。大型世界备份前请先确认可用磁盘空间。

## 常用调节

- `user_jvm_args.txt` 初始 2 GiB、最高 6 GiB，留足系统和原生缓存余量。客户端与服务端同机时还需给客户端预留内存。
- 默认参数 `-Xss8M` 给每条 Java 线程设置 8 MiB 的栈上限，减少多地同时退出、集中卸载区块时的栈溢出风险。保留此行，单独按需要调节堆大小。大量区块刚生成时，停服保存可能要等一会儿。看到 `All dimensions are saved` 并确认进程结束后再移动或恢复世界。
- `server.properties` 默认实际视距 10、模拟距离 6。首次开服前可改 `level-seed`，留空随机生成。使用常规世界类型才能按本包预期生成地貌。
- `config/ftbchunks-world.snbt` 控制领地与在线强制加载。个人默认 9 个强载区块，团队至多 36 个。跨区块线路的首尾和沿线需一起考虑。所有队员离线后暂停该队的强载。
- `config/ftbessentials.snbt` 在首次启动时生成，家、传送冷却等在此调整。初始模板位于 `defaultconfigs`。首测的开局和组队指引见包内的 `docs/1.2首测说明.md`。
- 地貌来自 [Tectonic](https://www.curseforge.com/minecraft/mc-mods/tectonic) 和 Stardust Labs 的 [Terralith 2.6.2](https://www.curseforge.com/minecraft/mc-mods/terralith/files/8222737)。两端按清单取得原版模组，新开默认世界即可，无需叠加地形数据包。原存档留在原实例。喜欢高地可试 `level-seed=427918844`。
- Distant Horizons 先画远处的山形，再逐渐补齐细节。专服新远景请求半径 48 区块，已存区域可向更远处同步。每名玩家每秒最多请求生成 4 次，传输上限 256 KiB/s，全服 2,048 KiB/s。首次到达暂时缺山或出现粗糙轮廓属正常。远景不让工厂保持运转。
- 多人同时开荒若服务端持续吃紧，可停服后将 `config/DistantHorizons.toml` 下的 `generationRequestRateLimit` 先调到 2。仍需减负时改为 `savedLodsOnly = true`、`generatorPlan = "CHUNKS_ONLY"`、`chunkGeneratorMode = "PRE_EXISTING_ONLY"`，重开后只向客户端提供已经生成的远景。保留视距 10 和模拟距离 6。
- 开服卡顿先看控制台 `spark tps`。先区分新地形生成、网络排队、内存停顿和机器运算，再做调整。spark 的[后台采样](https://spark.lucko.me/docs/Configuration)默认关闭，仍可按需诊断。
- 若网络不可达，请检查控制台最后列出的域名及错误。支持系统代理或标准的 `HTTPS_PROXY` 环境变量，值形如 `http://127.0.0.1:端口`。无需在配置里明文保存账号密码。
