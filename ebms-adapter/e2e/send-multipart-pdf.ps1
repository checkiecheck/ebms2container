<#
.SYNOPSIS
  Genereert een geldige PDF en stuurt die als ebMS2 multipart-bericht (Bult -> ILT) via RabbitMQ
  (ebms.exchange). De bytes gaan NIET door RabbitMQ: de PDF wordt in de payload-store van de
  orchestrator gezet en het bericht verwijst ernaar (attachments[].ref). De orchestrator verstuurt
  het als multipart/related met een eb:Manifest en een binair MIME-deel.

.DESCRIPTION
  De payload-store is de map waar ebms.payload.store-path (EBMS_PAYLOAD_STORE_PATH) van de orchestrator
  naar wijst. Zorg dat die vanaf deze machine schrijfbaar is (bijv. een Vagrant synced folder) en geef
  het lokale pad op met -StoreDir. Heb je de PDF al in de store staan, gebruik dan -PayloadRef.

  Alleen ONGETEKENDE profielen: bijlagen bij TestSigned* acties worden door de orchestrator nog
  geweigerd (ATTACHMENTS_NOT_SUPPORTED). Het script waarschuwt daarvoor.

  Het script ziet alleen de kant van de orchestrator (status, envelop, ACK). Controleer bij de partner
  zelf of de bytes kloppen: vergelijk de SHA-256 die het script toont met die van het ontvangen bestand.

.EXAMPLE
  .\send-multipart-pdf.ps1 -StoreDir Z:\payloads
  .\send-multipart-pdf.ps1 -StoreDir Z:\payloads -SizeMB 3 -Action TestUnsignedWithAck
  .\send-multipart-pdf.ps1 -PayloadRef out/bestaand.pdf
  .\send-multipart-pdf.ps1 -StoreDir Z:\payloads -PdfPath C:\integratieland\test3mb.pdf -KeepPdf
#>
param(
    [string]$RmqUrl      = 'http://192.168.56.30:15672',
    [string]$RmqUser     = 'ebms_amqp',
    [string]$RmqPassword = 'secret_amqp',
    [string]$VHost       = 'ebms',
    [string]$OrchUrl     = 'https://bult.bz:8844',

    [string]$CpaId       = 'CPA-BULT-ILENT-MAIN-001',
    [string]$From        = '00000000000101010101',   # Bult
    [string]$To          = '00000001851407742000',   # ILT
    [string]$FromRole    = 'Initiator',
    [string]$ToRole      = 'Responder',
    [string]$Service     = 'http://test.ilent.nl/services/TestService',
    [string]$ServiceType = 'string',
    # Ongetekend: TestUnsignedNoAck | TestUnsignedWithAck  (TestSigned* wordt voor bijlagen nog geweigerd)
    [string]$Action      = 'TestUnsignedWithAck',

    # Lokaal pad naar de payload-store van de orchestrator (de PDF wordt hier neergezet)
    [string]$StoreDir    = '',
    # Verwijzing binnen de store; zonder -StoreDir wordt een bestaand bestand verondersteld
    [string]$PayloadRef  = '',

    [int]$SizeMB         = 3,
    [string]$PdfPath     = '',
    [switch]$KeepPdf,
    [int]$TimeoutSec     = 60
)

$ErrorActionPreference = 'Stop'

if (-not $StoreDir -and -not $PayloadRef) {
    throw "Geef -StoreDir (lokaal pad naar de payload-store van de orchestrator) of -PayloadRef (bestaand bestand in de store)."
}
if ($Action -like 'TestSigned*') {
    Write-Warning "Bijlagen bij ondertekende profielen worden nog niet ondersteund: verwacht status FAILED met ATTACHMENTS_NOT_SUPPORTED."
}

# Ondersteuning voor zelfondertekend TLS-certificaat op bult.bz:8844 in zowel PS 5.1 als PS 7+
if ($PSVersionTable.PSVersion.Major -lt 6) {
    Add-Type @"
using System.Net;
using System.Security.Cryptography.X509Certificates;
public class TrustAllCertsPolicy : ICertificatePolicy {
    public bool CheckValidationResult(ServicePoint srvPoint, X509Certificate cert, WebRequest req, int problem) { return true; }
}
"@ -ErrorAction SilentlyContinue
    [System.Net.ServicePointManager]::CertificatePolicy = New-Object TrustAllCertsPolicy
}

function Invoke-Api {
    param([string]$Method, [string]$Uri, [hashtable]$Headers = @{}, [string]$Body = $null)
    $params = @{ Method = $Method; Uri = $Uri; Headers = $Headers; ContentType = 'application/json' }
    if ($null -ne $Body) { $params.Body = $Body }
    if ($PSVersionTable.PSVersion.Major -ge 6) { $params.SkipCertificateCheck = $true }
    Invoke-RestMethod @params
}

function Get-Sha256Hex {
    param([byte[]]$Bytes)
    $hash = [System.Security.Cryptography.SHA256]::Create().ComputeHash($Bytes)
    -join ($hash | ForEach-Object { $_.ToString('x2') })
}

function New-ValidPdfBytes {
    param([int]$TargetBytes, [string]$Label)

    $enc = [System.Text.Encoding]::ASCII
    $ms = New-Object System.IO.MemoryStream
    $offsets = @{}

    $write = { param([string]$s) $b = $enc.GetBytes($s); $ms.Write($b, 0, $b.Length) }

    & $write "%PDF-1.4`n"
    $offsets[1] = $ms.Position
    & $write "1 0 obj`n<< /Type /Catalog /Pages 2 0 R >>`nendobj`n"
    $offsets[2] = $ms.Position
    & $write "2 0 obj`n<< /Type /Pages /Kids [3 0 R] /Count 1 >>`nendobj`n"
    $offsets[3] = $ms.Position
    & $write "3 0 obj`n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>`nendobj`n"
    $offsets[5] = $ms.Position
    & $write "5 0 obj`n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>`nendobj`n"

    $textStream = "BT /F1 14 Tf 50 780 Td (ebMS2 Multipart Test Bult -> ILT | $Label) Tj ET`n"
    # Reserveer ruimte voor object 4 wrapper + xref + trailer (~350 bytes)
    $overhead = $ms.Position + 360 + $textStream.Length
    $padLen = [Math]::Max(0, $TargetBytes - $overhead)
    $padLine = ("% " + ("X" * 98) + "`n")
    $fullChunks = [Math]::Floor($padLen / $padLine.Length)
    $remainder  = $padLen % $padLine.Length

    $sb = New-Object System.Text.StringBuilder ($padLen + $textStream.Length + 16)
    [void]$sb.Append($textStream)
    for ($i = 0; $i -lt $fullChunks; $i++) { [void]$sb.Append($padLine) }
    if ($remainder -gt 2) {
        [void]$sb.Append("% " + ("X" * ($remainder - 3)) + "`n")
    } elseif ($remainder -gt 0) {
        [void]$sb.Append("`n" * $remainder)
    }

    $streamContent = $sb.ToString()
    $offsets[4] = $ms.Position
    & $write "4 0 obj`n<< /Length $($streamContent.Length) >>`nstream`n$streamContent`nendstream`nendobj`n"

    $xrefPos = $ms.Position
    & $write "xref`n0 6`n0000000000 65535 f `n"
    for ($obj = 1; $obj -le 5; $obj++) {
        & $write ("{0:D10} 00000 n `n" -f $offsets[$obj])
    }
    & $write "trailer`n<< /Size 6 /Root 1 0 R >>`nstartxref`n$xrefPos`n%%EOF`n"

    $bytes = $ms.ToArray()
    $ms.Dispose()
    return $bytes
}

$mid = "ps-mp-$([guid]::NewGuid().ToString('N').Substring(0, 12))"

# ── 1. PDF bepalen en in de payload-store zetten ──────────────────────────────
if ($PayloadRef -and -not $StoreDir) {
    Write-Host "1. Bestaande payload gebruiken: $PayloadRef"
    $pdfBytes = $null
    $sha = $null
} else {
    if ($PdfPath) {
        Write-Host "1. PDF lezen uit $PdfPath..."
        $pdfBytes = [System.IO.File]::ReadAllBytes($PdfPath)
    } else {
        $targetBytes = $SizeMB * 1MB
        Write-Host "1. Geldige PDF van $SizeMB MB ($targetBytes bytes) genereren voor $mid..."
        $pdfBytes = New-ValidPdfBytes -TargetBytes $targetBytes -Label $mid
    }
    $sha = Get-Sha256Hex $pdfBytes
    Write-Host "   Grootte: $($pdfBytes.Length) bytes   SHA-256: $sha"

    if (-not $PayloadRef) { $PayloadRef = "out/$mid.pdf" }
    $target = Join-Path $StoreDir ($PayloadRef -replace '/', [IO.Path]::DirectorySeparatorChar)
    New-Item -ItemType Directory -Force -Path (Split-Path $target) | Out-Null
    [System.IO.File]::WriteAllBytes($target, $pdfBytes)
    Write-Host "   In payload-store gezet: $target  (ref: $PayloadRef)"

    if ($KeepPdf) {
        $keepFile = Join-Path (Get-Location) "$mid.pdf"
        [System.IO.File]::WriteAllBytes($keepFile, $pdfBytes)
        Write-Host "   Lokale kopie: $keepFile"
    }
}

# ── 2. Bericht publiceren (alleen verwijzing, geen bytes) ─────────────────────
$header = [ordered]@{
    cpaId          = $CpaId
    conversationId = "conv-$mid"
    from           = @(@{ value = $From; type = 'urn:osb:oin' })
    to             = @(@{ value = $To;   type = 'urn:osb:oin' })
    service        = @{ value = $Service; type = $ServiceType }
    action         = $Action
    messageInfo    = @{
        messageId = $mid
        timestamp = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    }
}
if ($FromRole) { $header.fromRole = $FromRole }
if ($ToRole)   { $header.toRole   = $ToRole }

$attachment = [ordered]@{ contentType = 'application/pdf'; ref = $PayloadRef }
if ($sha) {
    $attachment.sha256 = $sha                # de orchestrator controleert dit voor het verzenden
    $attachment.size   = $pdfBytes.Length
}

$outboundMsg = [ordered]@{
    messageId   = $mid
    attachments = @($attachment)
    header      = $header
}

$rmqAuth = @{ Authorization = 'Basic ' + [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("${RmqUser}:${RmqPassword}")) }
$vh = [uri]::EscapeDataString($VHost)

$envelope = @{
    properties       = @{ content_type = 'application/json'; delivery_mode = 2 }
    routing_key      = 'outbound'
    payload          = (ConvertTo-Json -InputObject $outboundMsg -Depth 10 -Compress)
    payload_encoding = 'string'
} | ConvertTo-Json -Depth 10 -Compress

Write-Host "2. Publiceren op RabbitMQ ($VHost / ebms.exchange -> outbound)..."
$pub = Invoke-Api -Method 'POST' -Uri "$RmqUrl/api/exchanges/$vh/ebms.exchange/publish" -Headers $rmqAuth -Body $envelope
if (-not $pub.routed) { throw "Publicatie van $mid niet gerouteerd door RabbitMQ." }
Write-Host "   Gepubliceerd: $mid ($Action, 1 bijlage application/pdf, ref $PayloadRef)"

if (-not $OrchUrl) { return }

# ── 3. Status volgen ─────────────────────────────────────────────────────────
Write-Host "3. Wachten op verwerking en ACK van ILT (max ${TimeoutSec}s)..."
$finalStates = if ($Action -like '*WithAck') { 'DELIVERED', 'ACKNOWLEDGED', 'FAILED' } else { 'SENT', 'DELIVERED', 'ACKNOWLEDGED', 'FAILED' }
$deadline = (Get-Date).AddSeconds($TimeoutSec)
$outMsg = $null

do {
    Start-Sleep -Seconds 2
    $outPage = Invoke-Api -Method 'GET' -Uri "$OrchUrl/api/admin/messages?size=50&direction=OUTBOUND"
    $outMsg = $outPage.content | Where-Object { $_.messageId -eq $mid }
} while ((-not $outMsg -or $outMsg.status -notin $finalStates) -and (Get-Date) -lt $deadline)

$inPage = Invoke-Api -Method 'GET' -Uri "$OrchUrl/api/admin/messages?size=50&direction=INBOUND"
$ackMsg = $inPage.content | Where-Object { $_.refToMessageId -eq $mid }

# De envelop die de orchestrator heeft verstuurd moet een eb:Manifest met cid:-verwijzing bevatten
$manifestOk = $false
if ($outMsg -and $outMsg.rawSoapXml) {
    $manifestOk = ($outMsg.rawSoapXml -match 'Manifest') -and ($outMsg.rawSoapXml -match 'href="cid:')
}

[pscustomobject]@{
    Direction   = 'OUTBOUND'
    MessageId   = $mid
    Action      = $Action
    Payload     = if ($pdfBytes) { "$($pdfBytes.Length) bytes" } else { $PayloadRef }
    SHA256      = $sha
    Manifest    = $manifestOk
    Status      = $outMsg.status
    Error       = $outMsg.errorMessage
} | Format-List

if ($outMsg.status -eq 'FAILED') {
    Write-Host "Mislukt: zie Error hierboven (bijv. PAYLOAD_NOT_FOUND = bestand niet in de store van de orchestrator)." -ForegroundColor Yellow
} elseif ($outMsg.status -in 'SENT', 'DELIVERED', 'ACKNOWLEDGED') {
    Write-Host "Verzonden als multipart. Controleer bij de partner of het ontvangen bestand SHA-256 $sha heeft." -ForegroundColor Green
}

if ($ackMsg) {
    Write-Host "Ontvangen ACK van ILT:"
    $ackMsg | Select-Object timestamp, direction, messageId, refToMessageId, action, status | Format-Table -AutoSize
}
