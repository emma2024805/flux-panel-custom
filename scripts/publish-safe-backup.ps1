param(
  [string]$SourceRepo = "C:\Users\Administrator\flux-panel-refactor",
  [string]$TargetRepo = "C:\Users\Administrator\flux-panel-github-upload-20260823-1531\repo"
)

$ErrorActionPreference = "Stop"
$sourceRoot = (Resolve-Path -LiteralPath $SourceRepo).Path
$targetRoot = (Resolve-Path -LiteralPath $TargetRepo).Path

if (-not (Test-Path -LiteralPath (Join-Path $targetRoot ".git"))) {
  throw "备份目标不是 Git 仓库：$targetRoot"
}

$excludedDirs = @(".git", ".codex-temp", "deploy", "node_modules", "dist", "target", "build")
$excludedFiles = @("deploy-application-db.sql", ".env", ".env.*", "*.pem", "*.key")
$robocopyArgs = @($sourceRoot, $targetRoot, "/MIR", "/R:2", "/W:2", "/NFL", "/NDL", "/NP")
foreach ($dir in $excludedDirs) { $robocopyArgs += @("/XD", $dir) }
foreach ($file in $excludedFiles) { $robocopyArgs += @("/XF", $file) }

& robocopy @robocopyArgs | Out-Null
if ($LASTEXITCODE -ge 8) { throw "源码同步失败，robocopy 返回码：$LASTEXITCODE" }

Set-Location $targetRoot
$forbidden = @( "deploy-application-db.sql", "deploy", ".codex-temp" )
foreach ($path in $forbidden) {
  if (git ls-files -- "$path") { throw "备份仓库包含禁止上传路径：$path" }
}

git add -A
$staged = @(git diff --cached --name-only)
if (-not $staged) { Write-Output "没有需要备份的修改。"; exit 0 }

$stagedText = $staged -join "`n"
if ($stagedText -match '(^|/)(\.env|\.env\..*\.local|deploy-application-db\.sql|.*\.pem|.*\.key)$') {
  git reset -- .
  throw "暂存区包含环境文件、数据库导出或密钥文件，已取消提交。"
}

git diff --cached --check
$message = "backup: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')"
git commit -m $message
git push origin HEAD:beta-multi-entry
Write-Output "已推送多入口测试源码备份到 beta-multi-entry：$message"
