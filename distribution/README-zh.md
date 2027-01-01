# 拓境工业 @VERSION@ · 专用服务端

| 对应项目 | 版本或文件 |
| --- | --- |
| 专服和配套客户端 | @VERSION@ |
| Minecraft Java 版 | 1.21.1 |
| NeoForge | 21.1.268 |
| Java | 64 位 Java 21 |
| 核心 | `mods/frontier-@VERSION@.jar` |

玩家使用 `ProjectFrontier-Client-CurseForge-@VERSION@.zip`。客户端和服务端必须同版。开新世界可直接体验新的地形和矿点分布。兼容范围见[首测说明](docs/1.2首测说明.md)。

## 从 1.2.5 更新

1. 旧服输入 `stop`，等待进程结束。先用旧启动器执行 `start.bat --backup` 或 `sh start.sh --backup`，再复制**整个旧服目录**。以下操作只在副本中执行，切勿让两个进程共用世界或同时对外开服。
2. 将新版专服 ZIP 解压到另一个空目录。从旧服副本的 `mods/` 移出 `frontier-1.2.5.jar` 和 `DistantHorizons-3.5.0-1.21.1-fabric-neoforge.jar`。保留旧远景数据库和配置以便回退，客户端继续保留远景模组。
3. 从新包复制 `mods/frontier-@VERSION@.jar`、`frontier-setup.jar`、`DEPENDENCIES.tsv` 到对应位置。启动脚本如有自定义内容先比较再合并。只在缺失时添加 `config/ftbbackups3-server.snbt`。新版任务说明在 `config/ftbquests/quests/lang/zh_cn.snbt`。请先备份旧文件再更新这一个文件，本地改过文案时按差异合并。
4. 保留世界目录、`config/` 内其余文件、`defaultconfigs/`、`server.properties`、权限和名单、`eula.txt` 与 `user_jvm_args.txt`。不要将整个新服 ZIP 覆盖到旧服。默认白名单设置只影响全新安装。
5. 在副本中先 `--install` 再 `--verify`，命令见下方。新安装器自动补齐并校验 [FTB Backups 3](https://www.curseforge.com/minecraft/mc-mods/ftb-backups-3/files/10380295)。用同版客户端核对存档、队伍、电网和生产线后再开放。已生成地形不重铺。回退请恢复原服目录，切勿把新保存的世界交给旧版打开。

## 开服前核对

把配套客户端的 ZIP 发给玩家，服务端包留在主机上。先用独立目录开服，确认玩家能正常登录再开放测试。默认每位成员可认领 204,800 个区块，团队按成员相加，封顶 819,200。强制加载另计，仍为每人 9 个、每队最多 36 个。认领数量、强制加载数量和远景距离各自独立。

如果沿用已有配置，先正常停服并完整备份。在 `config/ftbchunks-world.snbt` 的 `claiming` 中核对 `max_claimed_chunks: 204800`、`hard_team_claim_limit: 819200` 和 `party_limit_mode: "sum"`。如果 `<世界目录>/serverconfig/ftbchunks-world.snbt` 存在，该文件优先，请同步核对。重启并让成员重新上线后查看地图额度。保留原有的白名单、权限和 `server.properties`。

## 第一次开服

团队成员完成 D01 后可以用个人合成终端。团队同时完成 D01、M1 后，成员在主世界使用公仓合成需要「取包」权限。存回公仓另需「存入」权限。

新服默认使用**生存模式、和平难度**。新世界默认死亡后保留物品和经验，旧世界沿用原游戏规则。想更改难度，可在开服前编辑 `server.properties` 中的 `difficulty=peaceful`，将值改成 `easy`、`normal` 或 `hard`。升级已有服务器时保留自己的配置。

1. 将整个 ZIP 解压到**独立的空目录**，保留其中的 `mods`、`config`、`defaultconfigs` 及启动器文件。建议路径简短。请勿与已有整合包共用目录。
2. 准备 **64 位 Java 21** 和稳定的互联网连接。已有 Java 21 可直接用，启动器不修改系统环境、路由或防火墙。机器装有多个 Java 时，可在当前终端指定 `FRONTIER_JAVA` 为 Java 21 可执行文件的完整路径。
3. 请服主本人阅读 [Minecraft EULA](https://www.minecraft.net/en-us/eula)。@EULA@ 若不同意，请勿开服。
4. Windows 双击 **start.bat**。Linux、macOS 在终端执行 **sh start.sh**。首次会下载并校验 NeoForge 安装器、官方服务端、库和公共模组，再调用官方安装器。首次安装清单中需要下载 @DOWNLOADS@ 项，约 @MIB@ MiB，另需空间解包和创建世界。不要手动替换游戏核心。网络中断后重试会复用已校验文件。
5. 控制台出现 `Done` 后，能连到此服并通过正版验证的玩家即可加入。**新服默认关闭白名单**。只邀请熟人时，先在控制台输入 `whitelist on`，再逐个输入 `whitelist add 玩家名`，添加服主和玩家后再开放端口。
6. 同机可连 `localhost`，局域网使用服务器的局域网地址。默认游戏端口是 TCP 25565。首次本机验证不需要公网地址。完成后在控制台输入 `stop` 并等待进程结束。

服务器没有预装测试世界、测试账号或管理员。默认启用正版验证、安全档案验证与存档同步写入，关闭白名单、PVP、RCON、查询接口和命令方块。喷气装备需要允许飞行。出生点周围可自行认领。玩家数上限 12 是可调配置，实际容量请用实测决定。

## 多人终局的选址和维护

- 先组队再认领。把中控台的 X、Z 坐标填入「天穹工程」，点「就近对齐」可以把边界收进 5 × 5 个区块。原地建造也可以，最多覆盖 6 × 6 个区块。全部建筑位置和接线都应在同队领地内。只认领中控所在区块会使检查失败。
- 默认每人可强载 9 个区块，团队合计不超过 36 个。独自经营时留在中控附近，让玩家加载工地，强载留给远端供料站。自动施工需要一名能施工的队员在中控 112 格内。区块未全部模拟时暂停工作。所有人离线后团队强载暂停。查看远景不会激活机器。
- 并网后，分厂受电器独立于主厂加载。点中控「受电」页的「定位」查看南侧电口坐标。请让原登记人妥善保留飞行记录，解散队伍或拆除前给存档做备份。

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

## 备份与还原

**自动备份**　FTB Backups 3 在有玩家在线或上次备份后有人来过时，每 60 分钟备份世界，写入 `ftbbackups3/`。首次开服没有旧备份时，第一名玩家加入后就可能触发首份备份。按 8 份和 20 GB 两项轮换。请给新备份预留额外空间。控制台输入 `ftbbackups3 time` 查看下次时间，`ftbbackups3 start` 立即备份，`ftbbackups3 status` 查看状态。自动备份不含服务器根目录下的配置、名单和可重建的远景缓存。

停服后在 `config/ftbbackups3-server.snbt` 调整 `backup_timer`（分钟）、`backups_to_keep`（份数）、`max_total_size`（容量）。如世界目录的 `serverconfig/` 下存在同名设置，以它为准。若没有备份命令，请检查主机环境中是否设置了 `FTB_BACKUPS_DISABLED`。该变量只要存在就会禁用此模组。

恢复时请停服并保留原世界，先在空目录解压，找到含 `level.dat` 的文件夹，将其作为独立测试副本的世界目录，名称与 `level-name` 一致。

**停服手动备份**　升级或大修前仍推荐用上表的 `--backup`。该备份含世界、配置、名单和 JVM 参数，不含可重新下载的外部模组与库。可在 `backups` 下找到。**还原前先停服并备份当前目录**，把旧世界移到别处，再将备份解压到同版本的干净服务端目录。切勿把两个世界的区域文件直接合并。大型世界备份前请先确认可用磁盘空间。

## 常用调节

- `user_jvm_args.txt` 初始 2 GiB、最高 6 GiB，留足系统和原生缓存余量。客户端与服务端同机时还需给客户端预留内存。
- 默认参数 `-Xss8M` 给每条 Java 线程设置 8 MiB 的栈上限，减少多地同时退出、集中卸载区块时的栈溢出风险。保留此行，单独按需要调节堆大小。大量区块刚生成时，停服保存可能要等一会儿。看到 `All dimensions are saved` 并确认进程结束后再移动或恢复世界。
- `server.properties` 默认实际视距 10、模拟距离 6。首次开服前可改 `level-seed`，留空随机生成。使用常规世界类型才能按本包预期生成地貌。
- `config/ftbchunks-world.snbt` 控制领地与在线强制加载。个人默认 9 个强载区块，团队至多 36 个。远景范围不会改变强载额度。所有队员离线后暂停该队的强载。
- `config/ftbessentials.snbt` 在首次启动时生成，家、传送冷却等在此调整。初始模板位于 `defaultconfigs`。首测的开局和组队指引见[首测说明](docs/1.2首测说明.md)。
- 地貌来自 [Tectonic](https://www.curseforge.com/minecraft/mc-mods/tectonic) 和 Stardust Labs 的 [Terralith 2.6.2](https://www.curseforge.com/minecraft/mc-mods/terralith/files/8222737)。两端按清单取得原版模组，新开默认世界即可，无需叠加地形数据包。原存档留在原实例。喜欢高地可试 `level-seed=427918844`。
- 专服默认不装 [Distant Horizons](https://www.curseforge.com/minecraft/mc-mods/distant-horizons)，不承担远景生成或远景传输。客户端会缓存服务器已发来的区块，逐步显示探索过的远景，未探索地区不会提前铺满。远景不让工厂保持运转。
- 开服卡顿先看控制台 `spark tps`。先区分新地形生成、网络排队、内存停顿和机器运算，再做调整。spark 的[后台采样](https://spark.lucko.me/docs/Configuration)默认关闭，仍可按需诊断。
- 若网络不可达，请检查控制台最后列出的域名及错误。支持系统代理或标准的 `HTTPS_PROXY` 环境变量，值形如 `http://127.0.0.1:端口`。无需在配置里明文保存账号密码。
