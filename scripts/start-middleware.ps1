# ============================================================
# E-Commerce Platform — 中间件启动脚本 (Windows PowerShell)
# 用法: .\scripts\start-middleware.ps1
# ============================================================
$ErrorActionPreference = "Stop"
$ProjectDir = Split-Path -Parent $PSScriptRoot

function Test-ServiceHttp($Url) {
    try {
        return (Invoke-WebRequest -Uri $Url -UseBasicParsing -TimeoutSec 5).StatusCode -eq 200
    } catch {
        return $false
    }
}

Write-Host "========================================" -ForegroundColor Cyan
Write-Host "  E-Commerce 中间件启动" -ForegroundColor Cyan
Write-Host "========================================" -ForegroundColor Cyan

# --------------- Docker Compose ---------------
Write-Host ""
Write-Host "[1/4] 启动 Docker 容器..." -ForegroundColor Yellow
Push-Location $ProjectDir
docker compose up -d
Pop-Location
Write-Host "容器已启动。" -ForegroundColor Green

# --------------- 等待就绪 ---------------
Write-Host ""
Write-Host "[2/4] 等待服务就绪..." -ForegroundColor Yellow

Write-Host -NoNewline "  MySQL ... "
do { Start-Sleep 2 } until (docker exec ecommerce-mysql mysqladmin ping -uroot -proot --silent 2>$null)
Write-Host "OK" -ForegroundColor Green

Write-Host -NoNewline "  Redis ... "
do { Start-Sleep 1 } until ((docker exec ecommerce-redis redis-cli -a root ping 2>$null) -match "PONG")
Write-Host "OK" -ForegroundColor Green

Write-Host -NoNewline "  Nacos ... "
do { Start-Sleep 3 } until (Test-ServiceHttp "http://127.0.0.1:8848/nacos/v3/admin/core/state/readiness")
Write-Host "OK" -ForegroundColor Green

Write-Host -NoNewline "  Elasticsearch ... "
do { Start-Sleep 3 } until (Test-ServiceHttp "http://127.0.0.1:9200/_cluster/health")
Write-Host "OK" -ForegroundColor Green

Write-Host -NoNewline "  MinIO ... "
do { Start-Sleep 2 } until (Test-ServiceHttp "http://127.0.0.1:9000/minio/health/live")
Write-Host "OK" -ForegroundColor Green

Write-Host -NoNewline "  Milvus ... "
do { Start-Sleep 2 } until (Test-ServiceHttp "http://127.0.0.1:9091/healthz")
Write-Host "OK" -ForegroundColor Green

# --------------- RocketMQ Topics ---------------
Write-Host ""
Write-Host "[3/4] 初始化 RocketMQ Topics ..." -ForegroundColor Yellow

$PythonArgs = @()
if (Get-Command py -ErrorAction SilentlyContinue) {
    $Python = "py"
    $PythonArgs += "-3"
} elseif (Get-Command python3 -ErrorAction SilentlyContinue) {
    $Python = "python3"
} elseif (Get-Command python -ErrorAction SilentlyContinue) {
    $Python = "python"
} else {
    throw "Python 3 is required for Merchant topic provisioning."
}
$ProvisionScript = Join-Path $ProjectDir "docker/rocketmq/provision-merchant-topics.py"
$ProvisionArgs = @($ProvisionScript, "--nameserver", "rocketmq-namesrv:9876",
    "--cluster", "DefaultCluster", "--queues", "4", "--wait-for-broker", "45", "--", "docker", "exec",
    "ecommerce-rmq-broker")
& $Python @PythonArgs @ProvisionArgs
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

$Topics = @(
    "order-created:4",
    "order-cancelled:4",
    "seckill-order:4",
    "seckill-stock-release:4",
    "order-paid:4",
    "order-refunded:4",
    "order-stock-reserved:4",
    "order-stock-consumed:4",
    "order-refund-required:4",
    "after-sale-refund-requested:4",
    "after-sale-stock-release:4",
    "product-created:4",
    "recommendation-signal:4"
)

foreach ($entry in $Topics) {
    $parts = $entry -split ":"
    $topic = $parts[0]
    $queues = $parts[1]
    Write-Host -NoNewline "  Creating $topic (queues=$queues)... "
    $result = docker exec ecommerce-rmq-broker ./mqadmin updateTopic `
        -n rocketmq-namesrv:9876 -c DefaultCluster -t $topic `
        -r $queues -w $queues 2>&1
    if ($result -match "success") {
        Write-Host "OK" -ForegroundColor Green
    } else {
        Write-Host "SKIP (may exist)" -ForegroundColor DarkYellow
    }
}

# --------------- Init SQL ---------------
Write-Host ""
Write-Host "[4/4] 初始化数据库 ..." -ForegroundColor Yellow
Get-Content "$ProjectDir\docs\init.sql" | docker exec -i ecommerce-mysql mysql -uroot -proot
Get-Content -LiteralPath "$ProjectDir\docs\sql\migrations\2026-11-29-admin-rbac-route-permissions.sql" -Raw |
    docker exec -i ecommerce-mysql mysql -uroot -proot
if ($LASTEXITCODE -ne 0) { throw 'Admin RBAC route permissions migration failed' }
Get-Content "$ProjectDir\ecommerce-recommendation\sql\init.sql" | docker exec -i ecommerce-mysql mysql -uroot -proot
Get-Content -LiteralPath "$ProjectDir\docs\sql\migrations\2026-11-28-buyer-after-sale.sql" -Raw |
    docker exec -i ecommerce-mysql mysql -uroot -proot
if ($LASTEXITCODE -ne 0) { throw 'Buyer after-sale migration failed' }
Get-Content -LiteralPath "$ProjectDir\docs\sql\migrations\2026-11-28-commerce-consistency.sql" -Raw |
    docker exec -i ecommerce-mysql mysql -uroot -proot
if ($LASTEXITCODE -ne 0) { throw 'Commerce consistency migration failed' }
Get-Content -LiteralPath "$ProjectDir\docs\sql\migrations\2026-11-28-checkout-operations.sql" -Raw |
    docker exec -i ecommerce-mysql mysql -uroot -proot
if ($LASTEXITCODE -ne 0) { throw 'Checkout and operations migration failed' }
Get-Content -LiteralPath "$ProjectDir\docs\sql\migrations\2026-11-28-fulfillment-refund-integrity.sql" -Raw |
    docker exec -i ecommerce-mysql mysql -uroot -proot
if ($LASTEXITCODE -ne 0) { throw 'Fulfillment and refund migration failed' }
Get-Content -LiteralPath "$ProjectDir\docs\sql\migrations\2026-11-29-seckill-stock-release.sql" -Raw |
    docker exec -i ecommerce-mysql mysql -uroot -proot
if ($LASTEXITCODE -ne 0) { throw 'Seckill stock release migration failed' }
Write-Host "数据库初始化完成。" -ForegroundColor Green

# --------------- Done ---------------
Write-Host ""
Write-Host "========================================" -ForegroundColor Cyan
Write-Host "  中间件全部就绪！" -ForegroundColor Green
Write-Host ""
Write-Host "  访问地址:"
Write-Host "    Nacos:    http://127.0.0.1:8849/"
Write-Host "    MinIO:    http://localhost:9001"
Write-Host "    ES:       http://localhost:9200"
Write-Host "    Druid:    http://localhost:{服务端口}/druid/sql.html"
Write-Host "    SBA:      http://localhost:8094/admin"
Write-Host ""
Write-Host "  启动后端:   cd <module> && mvn spring-boot:run"
Write-Host "========================================" -ForegroundColor Cyan
