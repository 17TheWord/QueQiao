# 旧线 Core 0.8.3 候选接入

本体基线 `89760dc8d1ec0b1ad8850c5ef24e4910fb4a3974`，分支 `feature/legacy-core-0.8.3-capabilities`。本体版本仍由 `version.txt` 提供，当前为 `0.6.1-beta.1`。Core dev 固定在 [68d92f4](https://github.com/17TheWord/queqiao-core/commit/68d92f4d433fc2c5a51c3df294e6c921eccebc6e)，坐标为 `io.github.17theword.queqiao:core:0.8.3-candidate-68d92f4d433fc2c5a51c3df294e6c921eccebc6e`。任务所列 [53072760118](https://github.com/17TheWord/queqiao-core/actions/runs/53072760118) 是 Core 基线 CI。本体候选的编译、产物和实服结果以接收后的新运行记录为准。

当前 `tool_version.txt` 固定 Core dev SHA `628886ec9a9b6a22ea6f9898af907f0a19b3906e`。提交身份统一后的 `601bdc11051e5bd2b63dc3d71f4a4c01c85792e6` 以及上文 SHA 和旧 CI 保留为历史验证证据。

## 兼容矩阵

下表依据各平台 `origin` 的 PlatformContext、命令注册器和事件入口。每行只选一个现有最低目标。S 表示 supported，U 表示 unsupported，? 表示 unknown。消息列依次为广播、私聊、标题、动作栏。玩家和世界列分别包含单项与列表。动态列包含注册和注销。控制台列指原生 `send_command` 的实现能力。表内是通知预期，尚未据此判定真服通过。

| 目标 | server_type | 消息 | 玩家 | 世界 | 控制台 | 动态 | 本体版本来源 | 首轮 Actions 计划 |
|---|---|---|---|---|---|---|---|---|
| GTNH 1.7.10 | forge | SSUU | S | S | S | S | Gradle 生成的 Tags.VERSION | 旧服 |
| Cleanroom 1.12.2 | forge | SSSS | S | S | S | S | QueQiao.VERSION，来自 Tags.VERSION | 旧服 |
| Fabric 1.16.5 | fabric | SSSS | S | S | S | S | FabricLoader 中 queqiao 的模组版本 | 玩家 |
| Forge 1.16.5 | forge | SSSS | S | S | S | S | FML ModList 中的模组版本 | 玩家 |
| NeoForge 1.21.1 | neoforge | SSSS | S | S | S | S | NeoForge ModList 中的模组版本 | 玩家 |
| Spigot 1.12.2 | spigot | SSSS | S | S | S | S | plugin.yml 的插件描述 | 构建 |
| Paper 1.17.1 | paper | SSSS | S | S | S | S | plugin.yml 的插件描述 | 构建 |
| Folia 1.21.4 | spigot | SSSS | S | S | S | S | plugin.yml 的插件描述 | 构建 |
| Velocity 3.3.0 | velocity | SSSS | S | U | S | S | @Plugin 使用的 BuildConstants.VERSION | 构建 |
| Vanilla minecraft | origin | S?SS | U | U | U | U | Shadow JAR 的 Implementation-Version | 对端 |

### 如何解读通知

- 各平台只声明 11 个内置主名，读取不可修改的映射。新调用不枚举玩家、不调度游戏任务、不试发命令或探测网络。模组容器和 Bukkit 插件描述在创建上下文时读取。Vanilla 从自身包元数据读取，散装类无版本时返回 null。Velocity 由 generateTemplates 重新生成常量，不能按仓库里遗留的 build/generated 副本推断版本。
- `server_version` 沿用宿主的服务端版本。Velocity 为代理版本，Bukkit 系是服务端版本字符串，Vanilla 沿用 `unknown`。Folia 沿用 spigot 类型，GTNH 和 Cleanroom 沿用 forge。Core 版本单独读取 `META-INF/io.github.17theword.queqiao/core/version.txt`。
- [Core 快照规则](https://github.com/17TheWord/queqiao-core/blob/68d92f4d433fc2c5a51c3df294e6c921eccebc6e/src/main/java/io/github/theword/queqiao/core/runtime/RuntimeCapabilities.java)再加入 `get_status` 和 `send_rcon_command`，共 13 个主名。`send_msg` 只列在 `broadcast.aliases`。状态查询由 Core 实现，Spigot、Folia、Velocity、Vanilla 未提供全局性能采集，不能由此推断有 TPS/MSPT。
- `support` 描述实现，`state` 受当前配置影响。关闭 `command.enable` 时，`send_command` 保留原 support，state 为 disabled。RCON 由 Core 声明 supported，关闭时 disabled，开启但未连接时 temporarily_unavailable。总开关 `enable: false` 停止协议响应和能力通知。503 本身无法区分配置关闭、未实现和暂不可用。
- GTNH 1.7.10 的两个显示方法仅发 S02PacketChat，原调用可能返回成功，不能承诺原生标题或动作栏。Cleanroom 使用 SPacketTitle。Velocity 有代理玩家和控制台，无后端世界查询。Folia 的控制台和世界操作沿用全局调度，玩家操作沿用区域调度。
- Vanilla 没有玩家目录，旧列表仍可返回 200 和空数组。没有原生控制台、世界查询和动态命令同步。广播、标题和动作栏经 RconMessageSender 转成命令，服端版本、RCON 和权限均可能影响投递。

### Core 契约边界

1. Vanilla 的原语明确声明私聊 unsupported，但保留了替换内置路由的 UnsupportedPrivateMessageApi。[Core 按实例身份认定内置路由](https://github.com/17TheWord/queqiao-core/blob/68d92f4d433fc2c5a51c3df294e6c921eccebc6e/src/main/java/io/github/theword/queqiao/core/runtime/QueQiaoRuntime.java#L137-L157)，因此线上为 unknown/unknown。旧调用仍返回 200 和“该接口不可用”。需要精确声明自定义实现时，需先由 Core 定义契约。
2. Core 无法表达 GTNH 的聊天降级，也不把 Vanilla 三种消息的 RCON 依赖传播到其 state。即使 RCON 关闭，这三项仍为 supported。对端仍须处理真实响应。
3. 反向连接仅能在升级前由对端验证凭据。升级成功后 Core 即可发通知，没有业务层鉴权确认信号。物理连接最多尝试一次，不保证首帧、必达或持续更新。重建连接时重新采集。客户端应忽略未知事件，未收到通知时仍按原协议请求。此次未改 Core 或对接端。

## 权限与可见性

`requires_permission` 是布尔开关，缺省 false。`listed` 缺省 true，关闭后隐藏帮助和补全，精确调用仍走原有权限、有效性和参数检查。声明不授予权限。玩家命令事件也不保证执行成功。

| 平台 | 权限来源与约束 |
|---|---|
| GTNH | CommandBase 根命令和补全先检查 canCommandSenderUseCommand(2, "queqiao")。动态权限开启后沿用相同等级。false 不能放宽根权限。 |
| Cleanroom | 根命令及补全走 checkPermission / canUseCommand(2, "queqiao")。动态检查沿用 ForgeCommandContext，规则同上。 |
| Forge、NeoForge | Brigadier 的受限非根节点和开启动态权限的节点检查命令来源 hasPermission(2)。 |
| Fabric | FabricTool.permissionCheck 在首轮用 hasPermissionLevel(2)，1.21.11 分支用 PermissionLevel.ADMINS。Brigadier 隐藏枚举时保留精确解析。 |
| Spigot、Paper、Folia | Bukkit CommandSender 检查 queqiao.&lt;动态名&gt;。Folia 的 plugin.yml 另声明 queqiao 默认 op，commands 项没有绑定该根权限。 |
| Velocity | 代理命令来源检查 queqiao.&lt;动态名&gt;，不代表后端服权限。 |
| Vanilla | 无原生命令树。RCON 使用目标服配置的凭据，独立于玩家权限。 |

## 运行与验收

17 接收后推送该分支，触发 [既有 candidate 工作流](../../.github/workflows/core-081.yml)。也可在支持手动触发的仓库选择同一分支。一次正常推送无需重复手动运行。该工作流只有 contents: read 权限，不触发正式 Maven、插件或模组发布。

1. candidate 检出指定 Core SHA，核对 HEAD，在 JDK 21 执行 `./gradlew publishToMavenLocal -PprojectVersion="$CORE_VERSION" -PsigningRequired=false --console=plain`。仅上传这个 Maven 版本目录作临时依赖。检查上下游的 core-*.jar 校验值一致。
2. 候选 verify 和独立真服 E2E 矩阵均设为 `max-parallel: 1`。每个矩阵内一次只运行一个目标，工作流之间不共用锁。请勿同时触发两套工作流或在低内存服务器并行启动游戏服和 Gradle。十个 verify 作业依次检查 tool_version.txt 与目标目录，下载到同一 ~/.m2 坐标，Gradle 初始化脚本添加 mavenLocal()。执行 `bash init.sh`，随后在目标目录执行 `bash gradlew build --console=plain`。每格单独校验成品中合并或嵌套的 Core 版本资源。四个仅构建目标还核对 plugin.yml 或 velocity-plugin.json 中的本体版本。
3. 玩家和旧服作业设置 `QQ_CAPABILITIES=1`，由 run.sh 启服后运行 capabilities.js。验证通知字段、与 get_status 一致的服务端元数据、两个软件版本、主名及别名、send_msg 调用、关闭开关与响应码。随后继续原玩家收发或旧服补全测试。旧服单独启用 command.enable 以执行 OP、撤销 OP 和带引号的参数补全检查，仅限新建回环测试服。
4. 对端作业先跑 Node 小测试，再以独立临时目录两次启动 Vanilla 成品。正向检查缺令牌、错误令牌、错误名称、自连来源被 1008 拒绝且没有帧。反向检查三个请求头、升级前 401、接受和断开重连。正反向各验新连接一次通知且旧连接无重复，另测总开关关闭。启用原生命令开关时 Vanilla 仍为 unsupported，命令、世界和注册调用预期 503。私聊和空玩家列表保留旧语义。
5. 失败先看具体目标及步骤，服端日志见 server-log-* 工件。不要把模拟通过计作真实候选通过。若成品缺失 Core 资源，先检查 Shadow、重映射或 Jar-in-Jar 产物，不能用本体版本填补。

只复查小测试时，从仓库根目录运行下列命令。需要 Node 22 和回环监听权限。测试读取实际模板，以模拟宿主覆盖通知和响应的两种顺序、没有通知、未知事件、错误 echo、版本及别名负例。

```sh
(cd tests/e2e && npm ci --no-audit --no-fund)
node --test tests/e2e/capabilities.test.js
```

有候选构建产物后，可单独在隔离环境运行相应检查。检查包时目录内只放该目标产物。

```sh
version=$(tr -d '\r\n' < version.txt)
python3 tests/e2e/check-package.py vanilla
node tests/e2e/vanilla-peers.js "QueQiao-jar/$version/QueQiao-vanilla+minecraft-$version.jar"
```

## 首轮之外

- 待编译及真服的其他目录共 17 个。Fabric 为 1.18.2、1.19.2、1.20.1、1.20.4、1.21、1.21.1、1.21.4、1.21.5、1.21.6、1.21.9、1.21.11。Forge 为 1.18.2、1.19.2、1.20.1、1.21。Spigot 为 1.13。Velocity 为 3.4.0。
- 四个仅构建平台仍需真服或代理验证。用对应加载器装载产物，在隔离环境检查版本、路由及玩家送达，Velocity 额外验证两个世界请求均返回 503，Folia 验证区域调度与 RCON 冷启动。Vanilla 还需联接实际服务端验 RCON 上下线、版本命令兼容与日志采集。
- 旧 1.21.11 Fabric 动态命令故障注入、完整权限与 listed 组合、热重载、压力及真实旧客户端互通均未纳入这轮。只运行当前候选工作流，通用 build/e2e 工作流未配置此本地候选依赖。
