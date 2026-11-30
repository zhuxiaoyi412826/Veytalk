#requires -Version 5
<#
  set-live-ip.ps1  -  One-shot LAN-IP switch for mobile WHIP live (MediaMTX).

  What it does:
    1. Asks for the LAN IP (default 127.0.0.1).
    2. Writes that IP into:
         - mediamtx.yml        -> webrtcAdditionalHosts (runtime dir + repo copy)
         - application.yml     -> im.live.mtx-* defaults (enabled/whip-base/api-base/hook-secret)
    3. Restarts the MediaMTX scheduled task and verifies the ports.

  You restart the BACKEND yourself afterwards (IDEA re-run, or a fresh `java -jar`).

  Note: IM_LIVE_BASE_URL is NOT a real config key and is intentionally not written.
        play-base-url stays relative (/hls), so IP changes never affect it.

  Run:  powershell -ExecutionPolicy Bypass -File set-live-ip.ps1
    or: set-live-ip.cmd   (works from cmd.exe / double-click)
#>

$ErrorActionPreference = 'Stop'

# ---------------------------------------------------------------- fixed paths --
$MtxDir     = 'D:\software\Githup\mediamtx_v1.21.4_windows_amd64'
$MtxYmlRun  = Join-Path $MtxDir 'mediamtx.yml'
$RepoRoot   = Split-Path -Parent $PSScriptRoot
$MtxYmlRepo = Join-Path $RepoRoot 'Docker\mediamtx\mediamtx.yml'
$AppYml     = Join-Path $RepoRoot 'im-bootstrap\src\main\resources\application.yml'
$TaskName   = 'MediaMTX'

# ---------------------------------------------------------------- fixed values --
$HookSecret = '415eee97229514d30b69902dc7bf20619f3557a605f29af1'
$ApiBase    = 'http://127.0.0.1:9997'   # backend -> MediaMTX kick, same machine

# ------------------------------------------------------------------- prompt IP --
$ip = Read-Host 'Enter the PC LAN IP that MediaMTX should advertise (default 127.0.0.1)'
if ([string]::IsNullOrWhiteSpace($ip)) { $ip = '127.0.0.1' }
$ip = $ip.Trim()

if ($ip -eq '127.0.0.1' -or $ip -eq 'localhost') {
    Write-Host ''
    Write-Host '[WARN] 127.0.0.1 is loopback. A phone on a DIFFERENT device cannot reach it.' -ForegroundColor Yellow
    Write-Host '       It only makes sense if publisher/player run on THIS same machine.'       -ForegroundColor Yellow
    $c = Read-Host 'Continue anyway? (y/N)'
    if ($c -notmatch '^[yY]') { Write-Host 'Aborted, nothing changed.'; exit 0 }
}

$whipBase = "http://${ip}:8889/live"
Write-Host ''
Write-Host ("IP         = " + $ip)
Write-Host ("whip-base  = " + $whipBase + "   (backend fills whipUrl; app may also set it by hand)")
Write-Host ("api-base   = " + $ApiBase + "   (internal, never changes with IP)")
Write-Host ("hook-secret= " + $HookSecret)
Write-Host ''

# --------------------------------------------------- helper: edit one YAML key --
# Replaces the value part of `  key: <value>` while preserving indentation,
# the ${ENV:default} form and surrounding newlines. Reads/writes UTF-8 (no BOM)
# so Chinese comments elsewhere are untouched. Idempotent.
function Set-YmlValue {
    param([string]$Path, [string]$Key, [string]$NewValue)
    if (-not (Test-Path -LiteralPath $Path)) { Write-Host ("[SKIP] missing " + $Path) -ForegroundColor DarkGray; return }
    $text = [System.IO.File]::ReadAllText($Path)
    $rx   = [regex] ('(?m)^([ \t]*' + [regex]::Escape($Key) + ':[ \t]*)([^\r\n]*)')
    if (-not $rx.IsMatch($text)) { Write-Host ("[!!] key '" + $Key + "' NOT found in " + $Path) -ForegroundColor Red; return }
    $repl = '$1' + $NewValue.Replace('$', '$$')          # escape $ so ${...} stays literal
    $new  = $rx.Replace($text, $repl)
    if ($new -ne $text) {
        [System.IO.File]::WriteAllText($Path, $new, (New-Object System.Text.UTF8Encoding($false)))
        Write-Host ("[OK]  " + [System.IO.Path]::GetFileName($Path) + " :: " + $Key) -ForegroundColor Green
    } else {
        Write-Host ("[==]  " + $Key + " already set to this value") -ForegroundColor DarkGray
    }
}

# ------------------------------------------- 1) mediamtx.yml webrtc candidates --
$hostsVal = '[' + $ip + ']   # set by set-live-ip.ps1'
Set-YmlValue -Path $MtxYmlRun  -Key 'webrtcAdditionalHosts' -NewValue $hostsVal
Set-YmlValue -Path $MtxYmlRepo -Key 'webrtcAdditionalHosts' -NewValue $hostsVal

# -------------------------------------- 2) application.yml backend mtx defaults --
Set-YmlValue -Path $AppYml -Key 'mtx-enabled'     -NewValue '${IM_LIVE_MTX_ENABLED:true}'
Set-YmlValue -Path $AppYml -Key 'mtx-whip-base'   -NewValue ('${IM_LIVE_MTX_WHIP_BASE:' + $whipBase + '}')
Set-YmlValue -Path $AppYml -Key 'mtx-api-base'    -NewValue ('${IM_LIVE_MTX_API_BASE:'   + $ApiBase    + '}')
Set-YmlValue -Path $AppYml -Key 'mtx-hook-secret' -NewValue ('${IM_LIVE_MTX_HOOK_SECRET:' + $HookSecret + '}')

# ---------------------------------------------------- 3) restart MediaMTX task --
Write-Host ''
Write-Host 'Restarting MediaMTX ...' -ForegroundColor Cyan
Get-Process mediamtx -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Seconds 2
schtasks /run /tn $TaskName | Out-Null
Start-Sleep -Seconds 4

# -------------------------------------------------------------------- verify --
$listen8889 = Get-NetTCPConnection -LocalPort 8889 -State Listen -ErrorAction SilentlyContinue
$listen8888 = Get-NetTCPConnection -LocalPort 8888 -State Listen -ErrorAction SilentlyContinue
$udp8189    = Get-NetUDPEndpoint    -LocalPort 8189           -ErrorAction SilentlyContinue
$proc       = Get-Process mediamtx  -ErrorAction SilentlyContinue

Write-Host ''
if ($proc) {
    Write-Host ("MediaMTX PID = " + ($proc.Id -join ',')) -ForegroundColor Green
} else {
    Write-Host 'MediaMTX is NOT running - check the scheduled task / mediamtx.log' -ForegroundColor Red
}
Write-Host ("  TCP 8889 (WHIP) : " + $(if ($listen8889) { 'LISTENING' } else { 'DOWN' }))
Write-Host ("  TCP 8888 (HLS)  : " + $(if ($listen8888) { 'LISTENING' } else { 'DOWN' }))
Write-Host ("  UDP 8189 (RTC)  : " + $(if ($udp8189)    { 'LISTENING' } else { 'DOWN' }))

# -------------------------------------------------------------------- handoff --
Write-Host ''
Write-Host 'Next steps (do these yourself):' -ForegroundColor Cyan
Write-Host '  1. Restart the BACKEND so it re-reads application.yml:'
Write-Host '       - IDEA: stop then Run ImApplication again (must re-run, hot reload is not enough)'
Write-Host '       - jar : if you run a pre-built jar, rebuild (mvn package) so the new yml is packed'
Write-Host '  2. In the app, the WHIP URL template is now:'
Write-Host ('       ' + $whipBase + '/{roomId}_{streamKey}/whip')
Write-Host '     (roomId / streamKey come from the live start response)'
Write-Host '  NOTE: IM_LIVE_BASE_URL does not exist in the backend config - it was intentionally skipped.'
Write-Host ''
Write-Host 'Done.' -ForegroundColor Green
