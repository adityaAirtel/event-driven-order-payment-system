<#
.SYNOPSIS
    Proves zero overselling by firing N concurrent orders for a product with availableStock = 1.
    Requires Docker infrastructure and all 4 Spring Boot services running (8081-8084).
#>
param(
    [int]$ConcurrentOrders = 10,
    [int]$WaitSeconds = 8
)

$ErrorActionPreference = "Stop"
$sku = "FLASH-SALE-" + [guid]::NewGuid().ToString("N").Substring(0, 6).ToUpper()

Write-Host "1. Creating flash-sale product $sku with availableStock = 1..." -ForegroundColor Cyan
$productBody = @{
    sku            = $sku
    name           = "Flash Sale Limited Item"
    price          = 100.00
    availableStock = 1
} | ConvertTo-Json

$product = Invoke-RestMethod -Method Post -Uri "http://localhost:8082/api/products" `
    -ContentType "application/json" -Body $productBody
$productId = $product.id
Write-Host "   Created productId=$productId sku=$sku stock=$($product.availableStock)"

Write-Host "2. Firing $ConcurrentOrders simultaneous POST /api/orders requests..." -ForegroundColor Cyan
$pool = [runspacefactory]::CreateRunspacePool(1, $ConcurrentOrders)
$pool.Open()

$jobs = for ($i = 1; $i -le $ConcurrentOrders; $i++) {
    $ps = [powershell]::Create()
    $ps.RunspacePool = $pool
    [void]$ps.AddScript({
        param($productId, $idx, $skuTag)
        $body = @{
            userId = [guid]::NewGuid().ToString()
            items  = @(@{
                productId = $productId
                quantity  = 1
                unitPrice = 100.00
            })
        } | ConvertTo-Json -Depth 4
        $idemKey = "conc-$skuTag-$idx-" + [guid]::NewGuid().ToString("N").Substring(0, 6)
        Invoke-RestMethod -Method Post -Uri "http://localhost:8081/api/orders" `
            -Headers @{ "Idempotency-Key" = $idemKey } `
            -ContentType "application/json" -Body $body
    }).AddArgument($productId).AddArgument($i).AddArgument($sku)
    [pscustomobject]@{ Pipe = $ps; Handle = $ps.BeginInvoke() }
}

$orderIds = @()
foreach ($job in $jobs) {
    $resp = $job.Pipe.EndInvoke($job.Handle)
    if ($job.Pipe.HadErrors -or -not $resp) {
        $errMsg = ($job.Pipe.Streams.Error | ForEach-Object { $_.ToString() }) -join "; "
        $job.Pipe.Dispose()
        throw "Concurrent order request failed: $errMsg"
    }
    $orderIds += $resp.orderId
    $job.Pipe.Dispose()
}
$pool.Close()
$pool.Dispose()
Write-Host "   Accepted $($orderIds.Count) concurrent order requests."

Write-Host "3. Waiting $WaitSeconds seconds for Outbox -> Kafka -> Inventory -> Payment -> Notification Saga..." -ForegroundColor Cyan
Start-Sleep -Seconds $WaitSeconds

$confirmed = 0
$cancelled = 0
$pending = 0
$succeededPayments = 0
$confirmedNotifs = 0
$outOfStockNotifs = 0
foreach ($oid in $orderIds) {
    $order = Invoke-RestMethod "http://localhost:8081/api/orders/$oid"
    switch ($order.status) {
        "CONFIRMED" {
            $confirmed++
            $pay = Invoke-RestMethod "http://localhost:8083/api/payments/order/$oid"
            if ($pay.status -eq "SUCCEEDED") { $succeededPayments++ }
        }
        "CANCELLED" { $cancelled++ }
        default     { $pending++ }
    }
    $notifs = Invoke-RestMethod "http://localhost:8084/api/notifications/order/$oid"
    foreach ($n in $notifs) {
        if ($n.type -eq "ORDER_CONFIRMED") { $confirmedNotifs++ }
        if ($n.type -eq "ORDER_CANCELLED_OUT_OF_STOCK") { $outOfStockNotifs++ }
    }
}

$finalProduct = Invoke-RestMethod "http://localhost:8082/api/products/$productId"
Write-Host "`n=== CONCURRENCY RESULT ===" -ForegroundColor Green
Write-Host "Total Orders        : $($orderIds.Count)"
Write-Host "CONFIRMED           : $confirmed (expected: 1)"
Write-Host "CANCELLED           : $cancelled (expected: $($ConcurrentOrders - 1))"
Write-Host "PENDING             : $pending (expected: 0)"
Write-Host "SUCCEEDED Payments  : $succeededPayments (expected: 1)"
Write-Host "ORDER_CONFIRMED Notif: $confirmedNotifs (expected: 1)"
Write-Host "OUT_OF_STOCK Notifs : $outOfStockNotifs (expected: $($ConcurrentOrders - 1))"
Write-Host "Final Available     : $($finalProduct.availableStock) (expected: 0)"
Write-Host "Final Reserved      : $($finalProduct.reservedStock) (expected: 0)"
Write-Host "Final Version       : $($finalProduct.version)"

if ($confirmed -ne 1 -or $cancelled -ne ($ConcurrentOrders - 1) -or $pending -ne 0 -or `
    $succeededPayments -ne 1 -or $confirmedNotifs -ne 1 -or $outOfStockNotifs -ne ($ConcurrentOrders - 1) -or `
    $finalProduct.availableStock -ne 0 -or $finalProduct.reservedStock -ne 0) {
    Write-Error "Overselling, duplicate payment, or incomplete Saga detected!"
    exit 1
}
Write-Host "PASS: Zero overselling confirmed across all 4 services!" -ForegroundColor Green
