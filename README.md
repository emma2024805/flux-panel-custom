# Flux Panel Custom

这是基于 `bqlpfy/flux-panel` 的自定义版本，保留旧隧道和转发逻辑，并包含已完成的用户管理、隧道权限、节点清理和多入口/多出口测试功能。

## 一键安装面板

需要一台全新或已安装 Docker 的 Ubuntu/Debian VPS。发布仓库必须允许公开下载发布资产，安装过程不会读取旧站数据库。

```bash
curl -fL https://github.com/emma2024805/flux-panel-custom/releases/download/v1.4.3-custom.1/panel_install.sh -o panel_install.sh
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

仓库只保存源码、迁移脚本和构建配置，不保存生产数据库导出、节点密钥、JWT、数据库密码或本机测试压缩包。生产数据只保留在安装服务器的 Docker 卷和本地备份中。

## 发布方式

推送 `main` 分支后，GitHub Actions 使用 Java 21、Node 20 和 Go 1.23 构建后端、前端及节点程序，生成安装包、校验文件和节点二进制发布资产。
