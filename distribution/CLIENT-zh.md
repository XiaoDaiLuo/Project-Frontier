# 拓境工业 @VERSION@ · 客户端

| 对应项目 | 版本或文件 |
| --- | --- |
| 客户端和专服 | @VERSION@ |
| Minecraft Java 版 | 1.21.1 |
| NeoForge | 21.1.268 |
| Java | 64 位 Java 21 |
| 核心 | `mods/frontier-@VERSION@.jar` |

## 从 1.2.5 更新

先退出游戏，备份**整个旧实例**。联机要和服主一起升级。想体验新地形、矿点分布，建议单独导入并开新世界。旧世界已生成的区块不会重铺，继续旧进度只在旧实例的副本上尝试。

1. 将本版 ZIP 导入全新实例。要增量升级，在**旧实例副本**的 `mods/` 中移出旧的 `frontier-1.2.5.jar`，从新实例复制 `frontier-@VERSION@.jar` 和 [`ftb-backups-3-21.1.6.jar`](https://www.curseforge.com/minecraft/mc-mods/ftb-backups-3/files/10380295)，每种只保留一份。客户端**保留** Distant Horizons。
2. 只在缺失时从新实例复制 `config/ftbbackups3-server.snbt`。保留 `saves/`、`options.txt`、按键、光影、地图、用户配置和服务器列表。新版任务说明在 `config/ftbquests/quests/lang/zh_cn.snbt`。请先备份旧文件再更新这一个文件，本地改过文案时按差异合并。
3. 先用副本核对背包、研究和生产线。需要回退时使用未改动的原实例与原存档，不要把新版保存的世界交给旧版打开。

## 导入前核对文件

先从发布方取得本版整包校验表 `SHA256SUMS.txt`。在下载目录打开 PowerShell，运行 `Get-FileHash -Algorithm SHA256 -LiteralPath .\ProjectFrontier-Client-CurseForge-@VERSION@.zip`。把输出的 64 位十六进制值与表中**客户端 ZIP** 那一行逐位核对，字母大小写不影响结果。`docs/DangoMusicCE/SHA256SUMS.txt` 只供核对播放器相关文件。

便携版 Prism Launcher 12 导入时可能弹出 **Easy There!**。本包直接把两个模组放在 ZIP 的 `overrides/mods/` 目录，核对提示中的文件名和 ZIP 内容。

- 拓境工业核心 `frontier-@VERSION@.jar`
- DangoMusic 社区版 `dangomusicce-0.6.11+1.21.1-neoforge.jar`

确认来源可信、整包校验一致，且提示只涉及上述两项后再继续。若缺少校验表、校验不符、文件名不同或出现其他不明项，请先停止导入，向发布方核实。

## 导入并开始

1. 保持 `ProjectFrontier-Client-CurseForge-@VERSION@.zip` 完整。在 Prism Launcher 的「添加实例 → 导入」或 CurseForge 的「导入」中选中 ZIP，新建独立实例。不要覆盖旧实例，也不要复制旧版模组目录。
2. 首次导入需要联网获取清单中的 @FILES@ 个文件，游戏本体和运行库另计。若启动器提示手动下载，请按清单选取对应版本。导入后，`mods/` 内应有 @JARS@ 个模组 JAR，`shaderpacks/` 内应有 1 个光影包。可先给实例分配 6 GiB 内存。
3. 用新世界体验首测，联机前与服主核对上方版本。客户端和服务端必须是同一版本。先读[首测说明](docs/1.2首测说明.md)，确认本版的存档兼容范围与已知限制。请保留原实例和原存档，切勿用首测版直接打开唯一一份旧档。

客户端封面与专服图标相同。若启动器显示默认封面，可在实例的图标设置中选择实例目录的 `icon.png`，或从 ZIP 提取 `profileImage/frontier.png`。

客户端保留 Distant Horizons。联机时远景取自服务器曾发送给你的区块，探索过的地区会逐渐保留轮廓。未到访的远方不会提前生成。单人仍可在本地生成远景。

单人世界有玩家活动时，FTB Backups 3 默认每 60 分钟将世界备份到实例的 `ftbbackups3/`。同一实例按 8 份和 20 GB 轮换，请给新备份预留空间。备份不含可重建的远景缓存。联机世界由专服备份。

单人新建世界默认**和平**，死亡后保留物品和经验。创建时可修改难度和游戏规则。极限模式仍为困难。已有世界保留存档设置，联机遵循服务器设置。

完成 D01 后，按 **J → 材料仓 → 合成终端**。点进搜索框后用中文、全拼或拼音首字母搜库存，右击清空，按 **Enter** 退出编辑。打开 JEI 工作台配方，点 **+** 摆一份，按住 **Shift** 点 **+** 尽量多摆，再取出成品。

手持整机时，默认 **R** 转向、**M** 左右镜像、**Shift + R** 同时复位。要用 **M** 打开 FTB 地图，先换成普通工具或双手清空。「左右镜像」可在按键绑定中单独改键。吸附只表示接口对齐，施工前还要确认有操作权限。

客户端随包提供本版核心和 DangoMusic 社区版。社区版的源码与上游校验表在 `docs/DangoMusicCE/`。
