# OpenYSM 26.3 · NeoForge

本分支基于 [OpenYSM/OpenYSM](https://github.com/OpenYSM/OpenYSM/tree/1.20.1-forge) 的 `a515d44`，为 Minecraft 26.3 独立移植。当前版本为 **2.6.6.6-alpha.5**，使用 NeoForge 26.3.0.119 和 Java 25。上游项目的说明保存在 [README.upstream.md](README.upstream.md)。

[安装与命令](neoforge/README.md) · [联机复测](neoforge/TESTING.md) · [更新记录](CHANGELOG.md)

## 构建

在仓库根目录进入 `neoforge` 子项目。根目录的 Gradle 工程保留给上游旧版本。

```powershell
cd neoforge
.\gradlew.bat build
```

Linux 和 macOS 在同一目录执行 `./gradlew build`。构建会运行模型与同步协议检查，产物位于 `neoforge/build/libs/`。已安装完整客户端时也可以使用[离线构建](neoforge/README.md)。

## 使用

- 将构建出的 JAR 放入客户端的 `mods`。按 **Alt + Y** 打开菜单，按 **F5** 查看模型。可先用内置的 default 试用。
- 自有模型放在 `config/yes_steve_model/custom`。使用旧版 .ysm 或 .mxc 时，先按[导入说明](neoforge/README.md)在本地准备匹配缓存。仓库不包含私人模型、生成的缓存或官方 YSM 安装包。
- 联机时，专服与需要同步的客户端安装同一版 JAR，双方在信任的服务器上输入 `/openysm sync on`。默认关闭。服务端转发外观状态，各客户端自行匹配本地模型。此同步协议与官方 YSM 不互通。

当前支持部分 Molang、动画控制器、动作、换装和第一人称手臂/动画。独立粒子、音频、物理效果和作者自定义函数仍有兼容性限制。
