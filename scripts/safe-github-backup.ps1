param(
  [string]$Remote = "origin",
  [string]$Branch = "main"
)

$ErrorActionPreference = "Stop"
$repoRoot = Split-Path -Parent $PSScriptRoot
Set-Location $repoRoot

if (-not (Test-Path -LiteralPath ".git")) {
  throw "不是 Git 仓库：$repoRoot"
}

$forbidden = @(
  ".env",
  "deploy-application-db.sql",
  "deploy",
  ".codex-temp"
)
foreach ($path in $forbidden) {
  if (Test-Path -LiteralPath $path) {
    $tracked = git ls-files -- "$path" 2>$null
    if ($tracked) { throw "发现不应上传的敏感或运行时路径：$path" }
  }
}

git add -A
$staged = @(git diff --cached --name-only)
if (-not $staged) { Write-Output "没有需要备份的修改。"; exit 0 }

$stagedText = $staged -join "`n"
if ($stagedText -match '(^|/)(\.env[^/]*|deploy-application-db\.sql|.*\.pem|.*\.key)$') {
  git reset -- .
  throw "暂存区包含环境文件、数据库导出或密钥文件，已取消提交。"
}

git diff --cached --check
$message = "backup: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')"
git commit -m $message
git push $Remote "HEAD:$Branch"
Write-Output "已推送安全源码备份：$message"
