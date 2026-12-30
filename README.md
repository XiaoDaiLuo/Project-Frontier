# 拓境工业 · Project Frontier

**1.2.0-beta.1** · Minecraft Java 1.21.1 · NeoForge 21.1.268 · Java 21

这一版加入分阶段科研交付、团队材料仓、远端生产托管、混编货运列车和斜面传送带。

[玩家指南](docs/1.2首测说明.md) · [版本说明](https://github.com/XiaoDaiLuo/Project-Frontier/releases/tag/v1.2.0-beta.1) · [所有版本](https://github.com/XiaoDaiLuo/Project-Frontier/releases)

- [客户端](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.0-beta.1/ProjectFrontier-Client-CurseForge.zip) 用 CurseForge 或 Prism Launcher 导入完整 ZIP。
- [服务端](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.0-beta.1/ProjectFrontier-Server.zip) 解压到空目录，按包内 README-zh.md 确认 EULA、配置白名单和启动。
- [校验表](https://github.com/XiaoDaiLuo/Project-Frontier/releases/download/v1.2.0-beta.1/SHA256SUMS.txt) 供核对同版客户端和服务端。

## 构建

安装 64 位 JDK 21 和 Python 3.11 或更新版本，在项目根目录依次运行以下命令。

~~~powershell
python -B -X utf8 tools/restore.py
.\gradlew.bat build
python -B -X utf8 tools/package.py
~~~

Linux 或 macOS 将第二行换成 ./gradlew build。模组生成在 build/libs/，整合包位于 release/ 下。
