# 拓境工业 · Project Frontier

**Minecraft Java 1.21.1**　·　**NeoForge 21.1.268**　·　**Java 21**　·　[**1.2.6 测试版**](https://github.com/XiaoDaiLuo/Project-Frontier/releases/tag/v1.2.6)

从山谷里的一处矿点开始，把第一批粗铁送进车间。用传送带和管道串起多方块机器，架起跨山电网，再派一列混编货车把干货、液体和电能运回工厂。发射第一艘拓境号后，还有八座货港和三条集光环轨等着你建设。

[![湖岸工业园的高架输送线和加工车间](docs/screens/12/site-yard.png)](docs/1.2实机图录.md)

## 下载与安装

| 文件 | 用法 |
| --- | --- |
| [客户端 · CurseForge / Prism](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.6/ProjectFrontier-Client-CurseForge-1.2.6.zip) | 导入完整 ZIP，首次安装需要联网。建议先分配 6 GiB 内存。 |
| [专用服务端](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.6/ProjectFrontier-Server-1.2.6.zip) | 解压至空目录。按包内 `README-zh.md` 阅读并确认 EULA，运行 `start.bat` 或 `sh start.sh`。 |
| [SHA-256 校验表](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.6/SHA256SUMS.txt) | 核对同一版本的两份 ZIP。模组已内置，无需另外安装核心。 |

**已有存档请先停服备份，两端一起升级。** 从旧版迁移时，请在独立实例中测试存档副本。新地形和矿点只在新生成的区块出现。新服默认开启正版验证、关闭白名单。新世界默认和平，死亡保留物品和经验。

[1.2.6 更新说明与实机截图](docs/1.2.6更新说明.md) · [旧服升级步骤](docs/1.2.6更新说明.md#从-125-升级) · [安装与游玩](docs/1.2首测说明.md)

## 第一条产线

1. 按任务书做勘探仪，找铁、铜和煤。第一批 6 根导线留 4 根做线圈，另外 2 根给定位挡尺研究。
2. 按 **H** 看装配图，按 **P** 看现场投影。手持整机时用 **R** 转向、**M** 镜像。第 4 节可以一步步练习搭上坡传送带。
3. 在试验台选项目，点「提交研究材料」或接传送带。D01 交 50 份粗铁，解锁电热窑、个人材料仓和合成终端。完成 M1 可用团队公仓，完成 D03 可以搭工业温室。

![两台工业温室的普通与镜像布局](docs/screens/126/greenhouse.png)

## 仓储与自动化

按 **J → 材料仓**，用中文、拼音或首字母搜索。按住 **Shift** 点「背包存入」批量存料，默认保留快捷栏。个人仓与公仓均取消默认数量和种类配额。用合成终端时，点 JEI 工作台配方的 **+** 放入一份，按住 **Shift** 尽量多放。

| [查看仓内材料](docs/1.2首测说明.md#材料仓和施工取料) | [用库存合成](docs/1.2首测说明.md#在材料仓里合成) |
| --- | --- |
| ![个人仓批量入库](docs/screens/126/warehouse.png) | ![合成终端滚动查看材料](docs/screens/126/terminal.png) |

## 和队友建厂

在同队的厂区和野外之间直接架线即可供电。电塔中间经过的区块不用一直加载。跨越未加载区块的长传送带和管道仍需保持沿线加载，或使用 M4 托管。也可以用混编货列把远处矿区的货物运回厂里。详见[远厂与托管](docs/1.2首测说明.md#让远厂运转)。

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

Linux 或 macOS 将第二行换成 `./gradlew build`，并按系统配置使用 `python3`。模组生成在 `build/libs/`，双包和校验表生成在 `release/1.2.6/`。只核对已缓存的依赖可运行 `python -B -X utf8 tools/restore.py --check`。

[游戏源码与资源](src/) · [整合包配置](pack/) · [任务书生成工具](tools/campaign/) · [服务端安装程序与说明模板](distribution/)

第三方模组和资源沿用各自的许可。客户端中的 DangoMusic 社区版随附对应版本的源码和校验表，见导入后的 `docs/DangoMusicCE/`。
