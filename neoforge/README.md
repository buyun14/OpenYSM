# OpenYSM 26.3 预览版

以 OpenYSM 的 1.20.1-forge 分支 a515d44 为基线，独立构建 NeoForge 模组。沿用 yes_steve_model 模组 ID，请勿与其他 YSM 版本同时安装。默认只显示本地模型。alpha.5 起可以在同样安装本版的服务器上开启联机同步。

## 安装和使用

1. 使用 Minecraft 26.3、NeoForge 26.3.0.119 和 Java 25。关闭游戏后将 build/libs 里的 openysm-neoforge JAR 放进当前实例的 mods 目录。
2. 进入世界后按 F5 查看第三人称，默认使用 OpenYSM 自带的 Default 模型。按 Alt + Y 选择模型或切换贴图，按键可在控制设置中修改。也可用 /openysm menu。
3. 在当前实例的 config/yes_steve_model/custom/ 里放置模型文件夹或 ZIP。每个文件夹根目录须含 ysm.json。ZIP 允许多包一层目录。每个 ZIP 只放一个模型。使用预处理的 .ysm 或 .mxc 时，同时合并同级 compiled 目录。请使用来源可信的模型。
4. 重新打开菜单会刷新列表。选择保存在 config/yes_steve_model/openysm-26.json。选“恢复原版”即可关闭替换。彻底卸载时关游戏并移走 JAR，保留自己的模型文件。

| 客户端命令 | 作用 |
| --- | --- |
| /openysm list | 列出可选模型 |
| /openysm use default | 使用内置模型 |
| /openysm use 示例.zip | 加载文件，名称包含空格时直接输入完整名称 |
| /openysm texture 2 | 切换到第 2 张贴图，序号从 1 开始 |
| /openysm texture skin_pink | 按原名切换贴图，可用 Tab 补全 |
| /openysm hand [on\|off] | 查看或开关第一人称自定义手臂（默认开启，写入本地配置） |
| /openysm actions | 查看当前模型的动作与设置编号 |
| /openysm play 动作名 | 播放额外动作，支持原始 ID 或唯一的菜单标题 |
| /openysm stop | 停止额外动作，保留当前形态变量与设置 |
| /openysm reset | 停止动作，重置当前模型的控制器、变量与设置，保留贴图 |
| /openysm option cfg1 1 | 修改作者提供的设置。单选序号从 0 开始，开关用 0 或 1 |
| /openysm var v.example 1 | 修改当前模型变量。也可用 r. 前缀设置漫游变量 |
| /openysm sync | 查看当前连接的同步状态、已显示人数与缺少本地模型的人数 |
| /openysm sync on | 开启当前服务器的双向外观同步 |
| /openysm sync off | 关闭当前服务器的外观同步，保留本地显示 |
| /openysm sync refresh | 增删模型或替换缓存后，重新匹配附近玩家的模型 |
| /openysm reload | 按当前选择重新读取文件 |
| /openysm off | 恢复原版并保存选择 |

## 多人游戏

1. 在 NeoForge 26.3.0.119 专服和需要同步的客户端分别安装同一个 JAR。服务端只需要 JAR，无需模型、导入器或 compiled 目录。客户端可以单独使用。此同步协议仅用于本移植版。
2. 每个客户端独立安装自己有权使用的模型。内置 default 可以直接试用。使用 .ysm、.mxc 或 ZIP 时，两端文件内容需相同，文件名可不同。原始 .ysm 和迁移后的 .mxc 各自有不同标识。解包目录根据清单及引用资源匹配。两端应使用相同版本的动画缓存和显示配置。
3. 双方加入同一服务器，按 Alt + Y 打开“本服同步”，或各自输入 /openysm sync on。仅在信任的服务器上开启。偏好按当前连接地址保存在 config/yes_steve_model/openysm-sync-26.json。关闭时输入 /openysm sync off。没有可用通道时不会显示同步按钮。
4. 用 /openysm sync 检查状态。附近玩家没有同款文件时显示原版皮肤。只有 .ysm 原件时会提示缺少 .oyc 缓存。补齐文件和 compiled 后执行 /openysm sync refresh。自己的文件有变化时再执行 /openysm reload。

网络只发送内容标识、贴图序号、动作编号、播放进度、设置与模型声明的部分数值变量。服务端按连接绑定玩家身份，仅向正在跟踪该玩家且已开启同步的客户端转发，离线清除状态。文件名、模型文件、贴图、程序和本地路径不会随同步上传。内容标识可能让已知文件的持有者识别当前使用的模型。

客户端优先载入 64 格内最近的 8 位已匹配玩家。大模型会占用额外内存和绘制时间。单次同步最多包含 64 项设置和 64 个数值变量，支持的绝对值不超过 10000。动作进度按游戏刻近似同步。加载模型或将视角转回角色时，额外动作会按经过的游戏刻跳到相应位置。动画控制器、插值、随机表情、镜头距离和物理效果仍由各客户端计算。主手装备由游戏同步。换上铁剑时，两端的女仆扫帚可能处于不同的动作帧。重登时自动恢复模型与贴图选择，临时动作与变量按模型初始状态重新开始。

## 导入旧模型

已拿到包含 custom 与 compiled 的配置时可以跳过导入。OpenYSM 客户端按 .ysm 或 .mxc 的 SHA-256 查找 compiled 里的 .oyc 网格缓存、.oya 动画缓存和可选 .json 显示配置。可以给模型文件改名，请保持缓存文件名不变。更换文件内容需要重新导入。仅复制 JAR 和 .ysm 会提示缺少缓存。没有 .oya 时沿用 alpha.2 的基础预览。

选择预处理的模型后，再按 Alt + Y → 动作。设置项可直接选标签、切换开关或按步长调整。部分动作会保持最后一帧或循环，部分形态在动作结束后仍会保留。用“停止动作”结束播放，用“重置模型”回到初始状态。切换同模型的贴图时保留菜单中手动选择的设置，跨模型或退出世界后不保存。

从 alpha.4 升级到 alpha.5 可保留现有缓存，只更换 JAR。从 alpha.3 升级时请同时更换 JAR 和配套的 compiled 文件，先备份自行调整过的 JSON。旧 .oya 可以读取，但缺少手臂轨道。若自行生成，请将原 .ysm 导入新的空目录，再合并自己的显示配置。

导入工具在游戏外运行，使用 [Yes Steve Model 的官方快照](https://github.com/YesSteveModel/YesSteveModel/releases/tag/3.0-snapshot1) 中的 ysm-3.0-snap2-forge+mc1.20.1.jar，启动前按 prepare.py 中的 SHA-256 校验。请勿将此 Forge JAR 放入 26.3 的 mods。实测环境为 Windows x64、JDK 25、Python 3 和 PCL 的本地 libraries，需已有 1.20.1 Forge 47.4.20 和 NeoForge 26.3.0.119 的依赖。缺失的依赖会列出，工具不自动下载。请用备份副本和独立输出目录。

```powershell
python importer/prepare.py --input "<模型目录>" --output "<独立输出目录>" --libraries "<.minecraft/libraries>" --official "<官方快照 JAR>" --java-home "<JDK 25>"
```

- 只处理输入目录第一层的 .ysm 和 .mxc。对旧版 .ysm 调用官方导入 API，在 mxc 目录另存迁移副本。编辑器源工程、作者原始图层无法由此恢复。
- 导入后将输出的 config 合并到实例，保留 mxc 作为备份。已有同名不同内容时工具会报错，请换用空目录。重复运行会跳过已经准备好的文件。用 alpha.2 备份目录的副本作为输出，并用原 .ysm 作为输入，可在原件和缓存匹配时补充 .oya。
- 若重新以 mxc 目录为输入，请另选输出位置。MXC 有自己的哈希和缓存。若 mxc 旁保留了原 config，渲染数据一致时工具会沿用对应显示配置。
- 可选的 compiled 目录内同名 JSON 仅影响本地显示。无 .oya 时用 hidden 隐藏骨骼及子树。有 .oya 时由动画轨道决定可见性，可用 animationHidden 强制隐藏。aliases 映射非标准骨名，scale 是额外倍率，范围为大于 0 且不超过 4。firstPersonArm 控制单模型是否启用第一人称手臂（默认 true），firstPersonScale 调整第一人称手臂额外比例（范围大于 0 且不超过 4，默认 1.0）。initialVariables 在载入和重置后应用，actionVariables 在播放指定 ID 前应用。只接受 v. 和 r. 开头的数值变量。下方只展示格式，实际骨名取决于模型。修改后用 /openysm reload 生效。

frontCamera 按动作 ID 设置第三人称正面镜头距离，范围为 4 到 16 格。只在播放对应动作时拉远，仍受地形遮挡限制。移除该项可恢复普通镜头。

启用差分贴图时，将贴图序号写入 patchTextures。它会把指定贴图中的非透明像素按原始坐标覆盖在第 1 张贴图上。完整换色贴图应省略这个选项。

当潜行动作依赖控制器且姿势异常时，可开启 simpleCrouch。它在站立或行走基础上弯曲躯干、膝盖并调整脚部朝向。使用 UpBody、Head、LeftLeg、LeftLowerLeg、LeftFoot 及对应的右侧骨骼，可用 aliases 适配不同的命名。默认关闭。

```json
{
  "hidden": ["ExampleEffect"],
  "animationHidden": [],
  "initialVariables": {"r.example": 0},
  "actionVariables": {"extra1": {"r.example": 1}},
  "frontCamera": {"extra1": 7},
  "aliases": {"LeftArm2": "LeftArm"},
  "scale": 1.0,
  "firstPersonArm": true,
  "firstPersonScale": 1.0,
  "patchTextures": [2, 3],
  "simpleCrouch": true
}
```

## 兼容范围

- 支持 files.player.model.main、files.player.texture、可选 files.player.animation.main。模型采用 Bedrock 的 minecraft:geometry 和骨骼立方体，贴图为最大 4096 × 4096 的 PNG。1.20.1 及 26.3 代码共用 BedrockParser 和 RawYsmModel。
- 支持数值关键帧的位移、旋转、缩放，基础动作包括 idle、walk、run、sneak、sneaking、sit。手持物优先挂载在左右手定位点。特殊动作、发光、隐身等情况下回落到原版。装备层、特殊物品姿势和非标准骨骼可能显示不准确。
- 游戏内不运行官方原生库。离线工具用官方公开接口将 main、arm、extra 和控制器数据写入 .oya。运行时按 OpenYSM 的并行预处理、移动、持物、额外动作、并行动画与装备次序逐层求值。旧式 parallel0 至 parallel7 的旋转会叠加到已有姿势上，位移和缩放仍按权重混合。有状态机接管的槽位按控制器规则求值，跨状态时采用目标状态指定的过渡时长。支持循环、保持、单次播放、状态条件、进出指令、线性过渡和部分骨骼插值。支持部分持物、挥动和使用动画，可读取当前骨骼的旋转、位移和缩放。
- 支持第一人称自定义手臂、Background 背景骨骼和 `fp_arm` / `fp.arm.*` 动画控制器（旧式 `parallel0`–`parallel7` 叠加与盔甲槽位动画）。旧版 `.oyc` v1 缓存可直接回退渲染主模型手臂子树，重新导入可生成包含专用 `arm` 模型与 `fp_arm` 动画的 `.oyc`/`.oya` v2 缓存。
- 本地 Molang 支持有限的数学、赋值、条件、循环、字符串比较、角色查询、第一人称/挥手查询和一阶/二阶运动。每帧有求值预算。未覆盖的查询或程序使用缺省值。用户自定义函数、跨实体上下文、完整物理、音频、独立粒子系统、专用运镜和第三方模组联动尚未接入。超出视野的特效可尝试调整游戏视场角。部分技能的显示时序、表情、持物位置可能与原版不同。

## 开发

在本目录用 JDK 25 执行以下 PowerShell 命令。根项目仍面向 1.20.1。

```powershell
.\gradlew.bat build
```

已安装完整 NeoForge 26.3.0.119 客户端并缓存 Gradle 和 ModDev 插件时，可直接读取版本 JSON 和 libraries 离线构建。

```powershell
.\gradlew.bat --offline "-Pinstance=<.minecraft 下的 versions 目录内的实例完整路径>" build
```

build 会执行 modelChecks，覆盖默认模型与贴图、关键帧采样、骨骼层级、持物与并行旋转、目标状态的过渡时长与中间帧、显示配置、中文目录、ZIP 及异常输入。追加 `"-PpreparedModels=<输出目录>/config/yes_steve_model/custom"` 可验证导入的模型与每张贴图，并在存在 .oya 时逐个采样可选动作、表单与移动状态。数值测试只验证可执行性和结果有限，视觉效果仍需进游戏检查。

联机部分还会检查状态包编解码、字段边界、动作进度和本地文件匹配。双客户端验证方法见 [联机测试](TESTING.md)。
