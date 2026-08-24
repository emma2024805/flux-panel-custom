# Flux Panel Stable Backup

这是老站当前已验证运行版本的稳定备份，保留旧隧道和转发逻辑，以及已经完成的用户管理、隧道权限、到期倒计时、默认额度、批量授权和依赖清理等修改。

默认分支发布的稳定安装包和运行成品**不包含多入口/多出口测试模块**。该模块的完整源码已独立保存在 `beta-multi-entry` 分支，避免测试功能混入生产安装包。默认分支仍保留历史源码用于追溯，但发布流程不会从这套测试源码构建稳定包。

## 一键安装面板

需要一台全新或已安装 Docker 的 Ubuntu/Debian VPS。发布仓库必须允许公开下载发布资产，安装过程不会读取旧站数据库。

```bash
curl -fL https://github.com/emma2024805/flux-panel-custom/releases/download/v1.4.3-stable.1/panel_install.sh -o panel_install.sh
chmod +x panel_install.sh
./panel_install.sh install
```

安装脚本会自动生成数据库密码和 JWT 密钥，默认面板端口为 `7366`，后端/节点端口为 `7365`，并使用 `flux-custom-*` 容器和独立数据卷，不会覆盖旧站容器。

## 一键安装节点被控端

面板的节点安装命令会自动指向本仓库的发布版本，节点只需要执行面板生成的命令即可。

## 更新、备份和状态

```bash
./panel_install.sh update
./panel_install.sh backup
./panel_install.sh status
```

更新前会把 `.env` 和数据库备份到安装目录下的 `backups/`。

## 代码与数据边界

仓库不保存生产数据库导出、节点密钥、JWT 或数据库密码。`stable-runtime` 保存从老站当前运行容器提取并校验的精确前后端成品；`stable-source/springboot-backend` 保存对应的稳定后端源码。

## 发布方式

推送 `main` 分支后，GitHub Actions 使用 `stable-runtime` 组装稳定面板安装包，并单独构建节点程序。工作流会检查前端中不存在多入口测试标记，避免再次混装。
