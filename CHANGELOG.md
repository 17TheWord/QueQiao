# Changelog

面向使用者记录重要变更。历史发布记录见 [GitHub Releases](https://github.com/17TheWord/QueQiao/releases)。

## [Unreleased]

### 新增

- WebSocket 连通后提供 `server_capabilities`，包含各 API 的别名、平台支持情况和当前运行状态，并分别报告 Core 与鹊桥本体的构建版本。

### 修复

- 动态命令注册和注销失败后恢复原命令快照，连接断开和停服时清理失效命令，持久化命令按原有生命周期保存。
- 统一动态命令路径、参数、权限检查及补全行为，支持带引号的 STRING 参数。
- Forge 和 NeoForge 的 `player_command` 保留玩家原始输入；该事件仍表示命令输入。
- GTNH 和 Cleanroom 补全入口遵循根命令 OP 权限。
- Folia 冷启动期间修复 RCON 初始化顺序。
