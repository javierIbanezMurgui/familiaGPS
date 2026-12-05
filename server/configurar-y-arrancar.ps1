<#
  FamiliaGPS: configura Tailscale Funnel y arranca el servidor.

  Uso (o doble clic en configurar-y-arrancar.cmd):
    powershell -ExecutionPolicy Bypass -File configurar-y-arrancar.ps1             configura y arranca
    powershell -ExecutionPolicy Bypass -File configurar-y-arrancar.ps1 -Reiniciar  para el servidor y lo vuelve a arrancar
    powershell -ExecutionPolicy Bypass -File configurar-y-arrancar.ps1 -Inicio     además, que arranque solo al iniciar sesión
    powershell -ExecutionPolicy Bypass -File configurar-y-arrancar.ps1 -Escritorio solo crea en el escritorio los accesos
                                                                               «FamiliaGPS - arrancar servidor» y «… - reiniciar servidor»
    -Silencioso: sin preguntas ni pausas (lo usa el arranque automático; lo que pase queda en configurar.log)

  Es seguro ejecutarlo varias veces: lo que ya está hecho no lo repite.
#>
param([switch]$Reiniciar, [switch]$Inicio, [switch]$Silencioso, [switch]$Escritorio)

# ---------------------------------------------------------------- Accesos directos en el escritorio
# Se crean apuntando a donde esté el proyecto en este PC (por eso no se guardan en git).
if ($Escritorio) {
  $cmd = Join-Path $PSScriptRoot 'configurar-y-arrancar.cmd'
  $desk = [Environment]::GetFolderPath('Desktop')
  $ws = New-Object -ComObject WScript.Shell
  foreach ($a in @(
      @{ Nombre = 'FamiliaGPS - arrancar servidor'; Args = ''; Icono = 1; Desc = 'Configura Tailscale Funnel y arranca el servidor de FamiliaGPS' },
      @{ Nombre = 'FamiliaGPS - reiniciar servidor'; Args = '-Reiniciar'; Icono = 229; Desc = 'Para y vuelve a arrancar el servidor de FamiliaGPS' })) {
    $l = $ws.CreateShortcut((Join-Path $desk "$($a.Nombre).lnk"))
    $l.TargetPath = $cmd
    $l.Arguments = $a.Args
    $l.WorkingDirectory = $PSScriptRoot
    $l.Description = $a.Desc
    $l.IconLocation = "$env:SystemRoot\System32\imageres.dll,$($a.Icono)"
    $l.Save()
    Write-Host "   OK  Creado en el escritorio: $($a.Nombre)" -ForegroundColor Green
  }
  exit 0
}

$ErrorActionPreference = 'Continue' # los errores se comprueban a mano (tailscale escribe en stderr)
$Puerto = 8080
$Dir = $PSScriptRoot
$Log = Join-Path $Dir 'servidor.log'        # salida del servidor (lo tiene abierto mientras funciona)
$LogScript = Join-Path $Dir 'configurar.log' # lo que hace este script
$Datos = Join-Path $Dir 'data.json'
$TS = Join-Path $env:ProgramFiles 'Tailscale\tailscale.exe'

function Paso($t) { if (-not $Silencioso) { Write-Host "`n== $t" -ForegroundColor Cyan } }
function Ok($t) { if (-not $Silencioso) { Write-Host "   OK  $t" -ForegroundColor Green } }
function Aviso($t) { if (-not $Silencioso) { Write-Host "   !!  $t" -ForegroundColor Yellow } }
function Registro($t) { Add-Content -Path $LogScript -Value "$(Get-Date -Format 'dd/MM/yyyy HH:mm:ss') [script] $t" -Encoding UTF8 }
function Fallo($t) {
  Registro "ERROR: $t"
  if (-not $Silencioso) { Write-Host "`n   ERROR: $t" -ForegroundColor Red; Read-Host "`nPulsa Intro para salir" | Out-Null }
  exit 1
}
function Pregunta($t) {
  if ($Silencioso) { return $false }
  return (Read-Host "   $t (s/n)") -match '^[sS]'
}
function Pausa($t) { if (-not $Silencioso) { Read-Host "   $t" | Out-Null } }

# ---------------------------------------------------------------- 1. Node.js
Paso 'Node.js'
if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
  Aviso 'Node.js no está instalado.'
  if ((Get-Command winget -ErrorAction SilentlyContinue) -and (Pregunta '¿Lo instalo ahora con winget?')) {
    winget install --id OpenJS.NodeJS.LTS -e --accept-package-agreements --accept-source-agreements
    $env:Path = [Environment]::GetEnvironmentVariable('Path', 'Machine') + ';' + [Environment]::GetEnvironmentVariable('Path', 'User')
  }
  if (-not (Get-Command node -ErrorAction SilentlyContinue)) { Fallo 'Instala Node.js desde https://nodejs.org y vuelve a ejecutar este script.' }
}
Ok "Node.js $(node --version)"

# ---------------------------------------------------------------- 2. Tailscale instalado y con sesión
Paso 'Tailscale'
if (-not (Test-Path $TS)) {
  Aviso 'Tailscale no está instalado.'
  if ((Get-Command winget -ErrorAction SilentlyContinue) -and (Pregunta '¿Lo instalo ahora con winget?')) {
    winget install --id Tailscale.Tailscale -e --accept-package-agreements --accept-source-agreements
  }
  if (-not (Test-Path $TS)) { Fallo 'Instala Tailscale desde https://tailscale.com/download/windows y vuelve a ejecutar este script.' }
}

function EstadoTS { try { & $TS status --json 2>$null | Out-String | ConvertFrom-Json } catch { $null } }
$estado = EstadoTS
# Al iniciar sesión en Windows, Tailscale puede tardar un poco en conectarse
$espera = if ($Silencioso) { 60 } else { 15 } # recién encendido el PC, Tailscale tarda unos segundos
if (-not $estado -or $estado.BackendState -ne 'Running') { Ok 'Esperando a que Tailscale se conecte...' }
for ($i = 0; $i -lt $espera -and (-not $estado -or $estado.BackendState -ne 'Running'); $i++) { Start-Sleep 2; $estado = EstadoTS }
if (-not $estado -or $estado.BackendState -ne 'Running') {
  if ($Silencioso) { Fallo 'Tailscale no tiene la sesión iniciada. Ejecuta el script con doble clic para iniciarla.' }
  Aviso 'Tailscale no tiene la sesión iniciada: se abrirá el navegador para entrar en tu cuenta.'
  & $TS up
  for ($i = 0; $i -lt 60 -and (-not $estado -or $estado.BackendState -ne 'Running'); $i++) { Start-Sleep 2; $estado = EstadoTS }
  if (-not $estado -or $estado.BackendState -ne 'Running') { Fallo 'No se pudo iniciar sesión en Tailscale.' }
}
$dns = ($estado.Self.DNSName).TrimEnd('.')
if (-not $dns) { Fallo 'Tailscale no da un nombre para este equipo (¿MagicDNS desactivado en la consola de Tailscale?).' }
$PublicUrl = "https://$dns"
Ok "Sesión iniciada; este equipo es $dns"

# ---------------------------------------------------------------- 3. Funnel en el puerto del servidor
Paso 'Tailscale Funnel (publicar en Internet)'
function FunnelActivo { (& $TS funnel status 2>&1 | Out-String) -match "proxy http://127\.0\.0\.1:$Puerto" }
if (-not (FunnelActivo)) {
  for ($intento = 1; $intento -le 3 -and -not (FunnelActivo); $intento++) {
    $salida = & $TS funnel --bg $Puerto 2>&1 | Out-String
    $url = [regex]::Match($salida, 'https://login\.tailscale\.com/\S+').Value
    if ($url) {
      if ($Silencioso) { Fallo "Funnel no está aprobado en tu cuenta de Tailscale. Apruébalo en $url" }
      Aviso 'Tienes que aprobar Funnel (y HTTPS) en tu cuenta de Tailscale. Se abre en el navegador:'
      Write-Host "      $url"
      Start-Process $url
      Pausa 'Cuando lo hayas aprobado, pulsa Intro'
    }
  }
  if (-not (FunnelActivo)) { Fallo "No se pudo activar Funnel. Salida de Tailscale:`n$salida" }
}
Ok "Funnel: $PublicUrl -> http://127.0.0.1:$Puerto"

# ---------------------------------------------------------------- 4. Código del círculo
Paso 'Código del círculo'
# El código y la dirección pública se guardan en server\.env (privado: no se sube a git)
$EnvFile = Join-Path $Dir '.env'
function LeerEnv($nombre) {
  if (-not (Test-Path $EnvFile)) { return $null }
  $m = Select-String -Path $EnvFile -Pattern "^\s*$nombre\s*=\s*(.+?)\s*$" -Encoding UTF8 | Select-Object -First 1
  if ($m) { return $m.Matches[0].Groups[1].Value.Trim('"', "'") }
}
function GuardarEnv($nombre, $valor) {
  $lineas = @(); if (Test-Path $EnvFile) { $lineas = @(Get-Content $EnvFile -Encoding UTF8) }
  $hay = $false
  $lineas = @($lineas | ForEach-Object { if ($_ -match "^\s*$nombre\s*=") { $hay = $true; "$nombre=$valor" } else { $_ } })
  if (-not $hay) { $lineas += "$nombre=$valor" }
  [IO.File]::WriteAllLines($EnvFile, [string[]]$lineas, (New-Object Text.UTF8Encoding $false))
}
$codigo = LeerEnv 'CIRCLE_CODE'
if (-not $codigo -and (Test-Path $Datos)) {
  $m = Select-String -Path $Datos -Pattern '"circleCode":"([^"]+)"' -Encoding UTF8 | Select-Object -First 1
  if ($m) { $codigo = $m.Matches[0].Groups[1].Value }
}
if ($codigo) {
  Ok 'Se mantiene el código guardado (server\.env)'
} else {
  # Primera vez: código aleatorio de 16 caracteres sin letras que se confundan (0/O, 1/I)
  $letras = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
  $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
  $bytes = New-Object byte[] 16; $rng.GetBytes($bytes)
  $codigo = (0..15 | ForEach-Object { $letras[$bytes[$_] % $letras.Length] }) -join ''
  $codigo = $codigo -replace '(.{4})(?!$)', '$1-'
  Ok 'Código nuevo creado'
}
if ((LeerEnv 'CIRCLE_CODE') -ne $codigo) { GuardarEnv 'CIRCLE_CODE' $codigo }
if ((LeerEnv 'PUBLIC_URL') -ne $PublicUrl) { GuardarEnv 'PUBLIC_URL' $PublicUrl }
$env:CIRCLE_CODE = $codigo

# ---------------------------------------------------------------- 5. Servidor
Paso 'Servidor de FamiliaGPS'
function ProcesoEnPuerto {
  $c = Get-NetTCPConnection -LocalPort $Puerto -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($c) { Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue }
}
$proc = ProcesoEnPuerto
if ($proc -and $Reiniciar) {
  if ($proc.ProcessName -ne 'node') { Fallo "El puerto $Puerto lo usa otro programa ($($proc.ProcessName)), no lo paro." }
  Stop-Process -Id $proc.Id -Force; Start-Sleep 1; $proc = $null
  Ok 'Servidor anterior parado'
}
if ($proc) {
  if ($proc.ProcessName -ne 'node') { Fallo "El puerto $Puerto lo usa otro programa ($($proc.ProcessName))." }
  Ok "Ya estaba en marcha (proceso $($proc.Id)). Usa -Reiniciar para reiniciarlo."
} else {
  $env:PUBLIC_URL = $PublicUrl
  Registro 'Arrancando FamiliaGPS'
  # cmd /c para añadir la salida al registro; sin ventana
  Start-Process -FilePath 'cmd.exe' -ArgumentList '/c', "node server.js >> `"$Log`" 2>&1" -WorkingDirectory $Dir -WindowStyle Hidden
  for ($i = 0; $i -lt 20 -and -not (ProcesoEnPuerto); $i++) { Start-Sleep 1 }
  if (-not (ProcesoEnPuerto)) { Fallo "El servidor no ha arrancado; mira $Log" }
  Ok "Arrancado (registro en $Log)"
}

# ---------------------------------------------------------------- 6. Comprobar desde Internet
Paso 'Comprobando la dirección pública'
$respondeFuera = $false
for ($i = 0; $i -lt 6 -and -not $respondeFuera; $i++) {
  try { $r = Invoke-WebRequest -Uri "$PublicUrl/" -UseBasicParsing -TimeoutSec 30; $respondeFuera = $r.StatusCode -eq 200 } catch { Start-Sleep 5 }
}
if ($respondeFuera) { Ok "$PublicUrl responde" } else { Aviso "$PublicUrl aún no responde (la primera vez el certificado HTTPS puede tardar un minuto)." }

# ---------------------------------------------------------------- 7. Arranque automático (opcional)
if ($Inicio) {
  Paso 'Arranque automático al iniciar sesión'
  $lnkPath = Join-Path ([Environment]::GetFolderPath('Startup')) 'FamiliaGPS servidor.lnk'
  $ws = New-Object -ComObject WScript.Shell
  $lnk = $ws.CreateShortcut($lnkPath)
  $lnk.TargetPath = (Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe')
  $lnk.Arguments = "-NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File `"$PSCommandPath`" -Silencioso"
  $lnk.WorkingDirectory = $Dir
  $lnk.Description = 'Configura Tailscale Funnel y arranca el servidor de FamiliaGPS'
  $lnk.Save()
  Ok "Creado $lnkPath"
}

# ---------------------------------------------------------------- Resumen
Registro "Listo: $PublicUrl"
if (-not $Silencioso) {
  Write-Host "`n================ FamiliaGPS en marcha ================" -ForegroundColor Green
  Write-Host "  Servidor (para la app):  $PublicUrl"
  Write-Host "  Código de círculo:       $codigo"
  Write-Host "  Mapa en el navegador:    $PublicUrl/#code=$codigo"
  Write-Host "  En este PC:              http://localhost:$Puerto"
  Write-Host "  No compartas el código fuera de la familia."
  Write-Host "  Recuerda: el portátil debe estar encendido y sin suspenderse."
  Read-Host "`nPulsa Intro para cerrar" | Out-Null
}
