# Changelog

面向使用者记录重要变更。历史发布记录见 [GitHub Releases](https://github.com/17TheWord/QueQiao/releases)。

## [Unreleased]

### 新增

- 普通 V2 事件同步提供 Core 与鹊桥本体版本字段，保持现有事件结构。
- WebSocket 新连接可收到 [`server_capabilities`](https://github.com/17TheWord/queqiao-docs/blob/dev/docs/events/v2/notice/server-capabilities.md)，查看 API 支持情况、运行状态及 Core 和鹊桥版本。

### 修复

- 动态命令注册或注销失败后恢复原定义，断线时清理该连接的命令，停服后保留持久化命令。
- 修复[动态命令](https://github.com/17TheWord/queqiao-docs/blob/dev/docs/api/v2/dynamic-command.md)的参数校验、权限与补全问题，支持带引号的 `STRING`。
- Forge 和 NeoForge 的 `player_command` 保留玩家原始输入。
- GTNH 和 Cleanroom 补全入口遵循根命令 OP 权限。
- Folia 冷启动期间修复 RCON 初始化顺序。
