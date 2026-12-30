# 拓境工业 · Project Frontier

**Minecraft Java 1.21.1**　·　**NeoForge 21.1.268**　·　**Java 21**　·　[**1.2.3-fix 测试版**](https://github.com/XiaoDaiLuo/Project-Frontier/releases/tag/v1.2.3-fix)

从山谷里的一处矿点开始，把第一批粗铁送进车间。用传送带和管道串起多方块机器，架起跨山电网，再派一列混编货车把干货、液体和电能运回工厂。发射第一艘拓境号后，还有八座货港和三条集光环轨等着你建设。

[![湖岸工业园的高架输送线和加工车间](docs/screens/12/site-yard.png)](docs/1.2实机图录.md)

## 下载与安装

| 文件 | 用法 |
| --- | --- |
| [客户端 · CurseForge / Prism](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.3-fix/ProjectFrontier-Client-CurseForge-1.2.3-fix.zip) | 导入完整 ZIP，首次安装需要联网。建议先分配 6 GiB 内存。 |
| [专用服务端](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.3-fix/ProjectFrontier-Server-1.2.3-fix.zip) | 解压至空目录。按包内 `README-zh.md` 阅读并确认 EULA，运行 `start.bat` 或 `sh start.sh`。 |
| [SHA-256 校验表](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.3-fix/SHA256SUMS.txt) | 核对同一版本的两份 ZIP。模组已内置，无需另外安装核心。 |

**从 1.2.3 升级只需换客户端核心，已有服务器可以继续运行。** 退出游戏，把实例 `mods/` 中的 `frontier-1.2.3.jar` 移出实例。打开上方客户端 ZIP，将 `overrides/mods/frontier-1.2.3-fix.jar` 放入实例的 `mods/`。只保留一个拓境工业核心。

新世界默认和平生存。首次安装建议使用独立实例。服务器默认开启正版验证和白名单。迁移旧服前请停服备份，再用副本验证。

## 第一条产线

1. 打开任务书，从勘探和手工加工起步。先留出 6 根导线，4 根做线圈，2 根留给 M0。
2. 按 **H** 看装配图，按 **P** 投影。手持整机时 **R** 转向、**M** 镜像放置。需要连续铺带时，用双点布线仪选择起点和终点。
3. 按 **J** 查生产用料和科研。第 3 章完成 **D01 铁线交班** 后，进入「材料仓 → 合成终端」。完成 **M1 分矿记号** 后，有取包权限的队员可以在主世界使用公仓合成。

| [用拼音和首字母找库存](docs/1.2首测说明.md#材料仓和施工取料) | [从 JEI 批量摆入工作台配方](docs/1.2首测说明.md#在材料仓里合成) |
| --- | --- |
| ![材料仓搜索木棍](docs/screens/12/terminal-warehouse.png) | ![用仓内铁锭批量合成铁块](docs/screens/12/terminal-crafting.png) |

在「控制 → 按键绑定」中搜索「打开材料仓」可自行设键。仓页打开后，移动鼠标不会转动镜头。按背包键（默认 **E**）或材料仓键返回上一层，直接打开仓页时则回到游戏。输入搜索词或数量时先按 **Esc** 退出编辑。

## 和队友建厂

先用 FTB Teams 组队，再认领设备、线路端子和塔基。每人可认领 204,800 个区块，团队合计最多 819,200 个。强制加载另计，每人 9 个，团队最多 36 个。架空线只跨过的空区块无需认领。要让远处的工厂运转，请按[远厂登记说明](docs/1.2首测说明.md#让远厂运转)办理托管。

[![专列通过山谷高架桥](docs/screens/12/rail-bridge.png)](docs/1.2实机图录.md#把不同工区连起来)

[新手指南](docs/1.2首测说明.md)　·　[扩产路线](docs/1.2扩产路线.md)　·　[镜像放置](docs/1.2镜像实拍.md)　·　[车间与铁路图集](docs/1.2实机图录.md)　·　[全部版本](https://github.com/XiaoDaiLuo/Project-Frontier/releases)

## 从源码构建

安装 **64 位 JDK 21** 和 **Python 3.11 或更高版本**。在项目根目录运行以下命令。首次构建需要联网。

```powershell
python -B -X utf8 tools/restore.py
.\gradlew.bat build
python -B -X utf8 tools/package.py
python -B -X utf8 tools/verify.py
```

Linux 或 macOS 将第二行换成 `./gradlew build`，并按系统配置使用 `python3`。模组生成在 `build/libs/`，双包和校验表生成在 `release/1.2.3-fix/`。只核对已缓存的依赖可运行 `python -B -X utf8 tools/restore.py --check`。

[游戏源码与资源](src/) · [整合包配置](pack/) · [任务书生成工具](tools/campaign/) · [服务端安装程序与说明模板](distribution/)

第三方模组和资源沿用各自的许可。客户端中的 DangoMusic 社区版随附对应版本的源码和校验表，见导入后的 `docs/DangoMusicCE/`。
