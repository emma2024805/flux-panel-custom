# Stable runtime manifest

这套运行成品于 2026-08-24 从老站当前健康运行的容器和前端挂载目录提取。

- 后端运行成品：发布时由 `stable-source/springboot-backend` 构建
- 老站提取版 SHA-256：`88a02da30863ed82eac39bab771d8a355ca376bc3d1c2c58f88a268e0940853a`
- 前端入口：`dist/index.html`
- 前端来源：老站 `/root/flux-panel-custom/releases/20260819-cleanup-usernames/dist`
- 多入口/多出口测试模块：不包含
- 节点安装命令：指向本仓库稳定发布版，并自动使用网站配置中的面板地址

多入口测试版完整保存在 GitHub 分支 `beta-multi-entry`。
