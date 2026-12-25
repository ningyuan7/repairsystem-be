param(
    [string]$BaseUrl = 'http://localhost:8080/api/v1',
    [string]$HqEmail = 'hq@repair-seed.example',
    [string]$HqPassword = $env:REPAIR_SEED_DEMO_PASSWORD,
    [switch]$TestAgent
)

$ErrorActionPreference = 'Stop'

if ([string]::IsNullOrWhiteSpace($HqPassword)) {
    throw "请通过 -HqPassword 或环境变量 REPAIR_SEED_DEMO_PASSWORD 提供总部管理员密码。"
}

function Invoke-RepairApi {
    param(
        [string]$Method,
        [string]$Path,
        [object]$Body = $null,
        [string]$Token = '',
        [switch]$WithIdempotency
    )
    $headers = @{ 'Content-Type' = 'application/json' }
    if (-not [string]::IsNullOrWhiteSpace($Token)) {
        $headers['Authorization'] = "Bearer $Token"
    }
    if ($Path.StartsWith('/auth/')) {
        $headers['X-Repair-CSRF'] = '1'
    }
    if ($WithIdempotency) {
        $headers['Idempotency-Key'] = [guid]::NewGuid().ToString()
    }
    $params = @{
        Method  = $Method
        Uri     = ($BaseUrl.TrimEnd('/') + $Path)
        Headers = $headers
    }
    if ($null -ne $Body) {
        $jsonBody = ($Body | ConvertTo-Json -Depth 10 -Compress)
        $params['Body'] = [System.Text.Encoding]::UTF8.GetBytes($jsonBody)
        $headers['Content-Type'] = 'application/json; charset=utf-8'
    }
    try {
        return Invoke-RestMethod @params
    } catch {
        $status = ''
        $detail = ''
        if ($_.Exception.Response) {
            try { $status = [int]$_.Exception.Response.StatusCode } catch {}
            try {
                $reader = New-Object System.IO.StreamReader($_.Exception.Response.GetResponseStream(), [System.Text.Encoding]::UTF8)
                $detail = $reader.ReadToEnd()
                $reader.Close()
            } catch {}
        }
        Write-Error "请求 $Method $Path 失败 (HTTP $status): $detail" -ErrorAction Stop
    }
}

Write-Host "[1/6] 登录总部管理员: $HqEmail"
$login = Invoke-RepairApi -Method POST -Path '/auth/login' -Body @{
    identifierType = 'EMAIL'
    identifier     = $HqEmail
    password       = $HqPassword
}
$token = $login.token.accessToken
if ([string]::IsNullOrWhiteSpace($token)) { throw "登录未返回 accessToken" }

Write-Host "[2/6] 查找已下单/部分到货的采购工单并演示物流事件收敛"
$tickets = Invoke-RepairApi -Method GET -Path '/repair/tickets?page=1&size=50' -Token $token
$targetPo = $null
foreach ($t in $tickets.items) {
    if ($t.procurementRequired) {
        $orders = Invoke-RepairApi -Method GET -Path "/repair/tickets/$($t.id)/purchase-orders" -Token $token
        $found = $orders | Where-Object { $_.status -in @('ORDERED', 'PARTIALLY_RECEIVED') } | Select-Object -First 1
        if ($found) { $targetPo = $found; break }
    }
}

if ($targetPo) {
    $waybill = "WB-DEMO-" + (Get-Date -Format 'yyyyMMddHHmmss')
    $shipment = Invoke-RepairApi -Method POST -Path "/repair/logistics/purchase-orders/$($targetPo.id)/shipments" -Token $token -WithIdempotency -Body @{
        carrierCode = 'CARRIER_B'
        waybillNo   = $waybill
        parcelCount = 2
        eta         = (Get-Date).AddDays(2).ToUniversalTime().ToString('o')
    }
    $sid = $shipment.shipment.id
    $sim = Invoke-RepairApi -Method POST -Path "/repair/logistics/shipments/$sid/simulate" -Token $token -Body @{
        scenario = 'OUT_OF_ORDER_DUPLICATE'
    }
    Write-Host "  -> 运单 #$sid ($waybill) 注入乱序+重复事件完成: received=$($sim.receivedCount), inserted=$($sim.insertedCount), dup=$($sim.duplicateCount), state=$($sim.effectiveState), draftCreated=$($sim.arrivalDraftCreated)"

    $drafts = Invoke-RepairApi -Method GET -Path '/repair/logistics/arrival-drafts?status=PENDING' -Token $token
    Write-Host "  -> 当前待确认到货草稿数: $($drafts.Count)"
} else {
    Write-Warning "未找到处于 ORDERED/PARTIALLY_RECEIVED 状态的采购单，已跳过物流演示造数。"
}

Write-Host "[3/6] 查找已完成工单并演示保修判断 + 售后退货冲正"
$completedTicket = $tickets.items | Where-Object { $_.status -eq 'COMPLETED' } | Select-Object -First 1
if ($completedTicket) {
    $warranty = Invoke-RepairApi -Method GET -Path "/repair/after-sales/warranty/tickets/$($completedTicket.id)" -Token $token
    Write-Host "  -> 工单 #$($completedTicket.id) 保修评估: category=$($warranty.categoryCode), inWarranty=$($warranty.inWarranty), partsDays=$($warranty.partsDays), laborDays=$($warranty.laborDays)"

    $afs = Invoke-RepairApi -Method POST -Path '/repair/after-sales/orders' -Token $token -WithIdempotency -Body @{
        type           = 'RETURN'
        sourceTicketId = [long]$completedTicket.id
        reason         = '端到端演示：退货并触发费用与资产冲正'
    }
    $afs = Invoke-RepairApi -Method POST -Path "/repair/after-sales/orders/$($afs.id)/review" -Token $token -WithIdempotency -Body @{ expectedVersion = $afs.version }
    $afs = Invoke-RepairApi -Method POST -Path "/repair/after-sales/orders/$($afs.id)/approve" -Token $token -WithIdempotency -Body @{ expectedVersion = $afs.version }
    $afs = Invoke-RepairApi -Method POST -Path "/repair/after-sales/orders/$($afs.id)/close" -Token $token -WithIdempotency -Body @{
        expectedVersion = $afs.version
        note            = '端到端演示：退货关闭并落冲正流水与 Outbox'
    }
    Write-Host "  -> 售后单 AS-$($afs.id) 已关闭: costReversals=$($afs.costReversals.Count), assetReversals=$($afs.assetReversals.Count)"
} else {
    Write-Warning "未找到 COMPLETED 工单，已跳过售后冲正演示造数。"
}

Write-Host "[4/6] 执行售后一致性对账"
$recon = Invoke-RepairApi -Method POST -Path '/repair/after-sales/reconcile' -Token $token
Write-Host "  -> 对账结果: consistent=$($recon.consistent), badAssets=$($recon.inconsistentAssetIds.Count), missingCostReversals=$($recon.missingCostReversalOrderIds.Count)"

Write-Host "[5/6] 校验报表冲正列与净支出"
$from = (Get-Date).AddDays(-90).ToUniversalTime().ToString('o')
$to = (Get-Date).AddMinutes(1).ToUniversalTime().ToString('o')
$overview = Invoke-RepairApi -Method GET -Path "/repair/reports/overview?from=$([uri]::EscapeDataString($from))&to=$([uri]::EscapeDataString($to))" -Token $token
Write-Host "  -> 报表总览: 采购总额=¥$($overview.purchaseAmount), 售后冲正=¥$($overview.reversalAmount), 采购净支出=¥$($overview.netPurchaseAmount)"

if ($TestAgent) {
    Write-Host "[6/6] 验证 Agent 会话创建与消息受理"
    $sess = Invoke-RepairApi -Method POST -Path '/agent/sessions' -Token $token -Body @{
        ticketId = if ($completedTicket) { [long]$completedTicket.id } else { $null }
    }
    $accepted = Invoke-RepairApi -Method POST -Path "/agent/sessions/$($sess.id)/messages" -Token $token -Body @{
        content = '查询当前工单的状态和保修情况'
    }
    Write-Host "  -> Agent 会话 $($sess.id) 已受理消息 $($accepted.messageId) (traceId=$($accepted.traceId))"
} else {
    Write-Host "[6/6] 未传 -TestAgent，已跳过 Agent 联调（开启 REPAIR_AGENT_ENABLED=true 后可加 -TestAgent 运行）"
}

Write-Host "[DONE] 端到端演示链路执行完毕！"
