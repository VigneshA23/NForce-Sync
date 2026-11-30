<#
  Builds a FILTERED copy of the Flyway migrations for a LOCAL dev/test database that has no pgvector, and writes a guarded
  launcher (start-local-backend.ps1) that will only start the backend against such a database.

  Why filtered: migration V92 runs CREATE EXTENSION vector, which a plain PostgreSQL 16 install does not have, so the full chain
  cannot run there. This copies backend/src/main/resources/db/migration WITHOUT the AI-assistant migrations that need it
  (V92, V93, V94, V95, V107). V119 is part of db/migration itself now, so it comes along with the rest. Nothing in the repo is changed.
  Checked: those five migrations create/alter only ai_* tables (V93/V94 merely point a foreign key at app_user); none touches
  project, allocation or audit_log, and no later migration depends on them.

  Usage (from the repo root):
      powershell -File backend\dev-seed\make-filtered-migrations.ps1 [-Out C:\path\to\folder] [-StartScript C:\path\start-local-backend.ps1]
  By default the filtered folder is %TEMP%\nforce-filtered-migrations and the launcher is written NEXT TO it
  (%TEMP%\start-local-backend.ps1), outside the repo.

  When it finishes it PRINTS the exact environment block to set (seven variables, JWT_SECRET included) and the one command to
  run: the generated launcher. Run ONLY that launcher, never mvnw directly: the launcher is what refuses to start against anything
  but a local _dev/_test database.
  WHY ALL SEVEN: application.yml imports application-local.yml UNCONDITIONALLY (it is not a profile), and that file holds the
  shared Neon settings. An environment variable beats it, but any variable you forget silently falls back to Neon. The launcher
  refuses to start unless the settings are safe (see its checks) and prints the effective values (never the password).
  The first start lets the backend's own Flyway build the schema from the filtered folder and record the history; check the
  Flyway log line "Database: jdbc:postgresql://localhost..." names your LOCAL database. Run
  backend\dev-seed\local-poc-clickthrough-seed.sql afterwards for sample data.
  This database can never use the full chain later (V92-V95 would show as missing): drop and rebuild it if you add pgvector.

  -IncludeProposed (default OFF): also copies V120 and V121 (and ONLY those two) from backend\db-proposed, so a LOCAL database
  can try the proposed Status Report migrations before the team applies them to the shared one. It throws, writing nothing, unless
  SPRING_DATASOURCE_URL is set in this shell to a local *_dev / *_test URL, and unless neither version already exists in
  db/migration. The output goes to a separate default folder (%TEMP%\nforce-filtered-migrations-proposed, marker
  .nforce-filtered-migrations-proposed) so a proposed chain can never be mistaken for the plain one.
  NOTE: an existing nforce_dev at Flyway version 119 will migrate up to 121 on the next start of the backend.
  Nothing in this script touches any database.
#>
param(
    [switch]$IncludeProposed,
    [string]$Out = (Join-Path $env:TEMP $(if ($IncludeProposed) { 'nforce-filtered-migrations-proposed' } else { 'nforce-filtered-migrations' })),
    [string]$StartScript = (Join-Path (Split-Path $Out -Parent) 'start-local-backend.ps1')
)

$ErrorActionPreference = 'Stop'
$repo      = Resolve-Path (Join-Path $PSScriptRoot '..\..')
$source    = Join-Path $repo 'backend\src\main\resources\db\migration'
$marker    = Join-Path $Out $(if ($IncludeProposed) { '.nforce-filtered-migrations-proposed' } else { '.nforce-filtered-migrations' })
$excluded  = '^V(92|93|94|95|107)__'
$proposedDir  = Join-Path $repo 'backend\db-proposed'
$proposedOnly = '^V(120|121)__.*\.sql$'   # the ONLY files -IncludeProposed may copy

if (-not (Test-Path $source))   { throw "Migrations folder not found: $source" }
if (-not (Test-Path (Join-Path $source 'V119__status_report_poc.sql'))) { throw "V119 not found in $source" }

if ($IncludeProposed) {
    # Local chains only: refuse unless this shell points at a local *_dev / *_test database (the same rule as the launcher it writes).
    $dbUrl = $env:SPRING_DATASOURCE_URL
    if ([string]::IsNullOrWhiteSpace($dbUrl) -or $dbUrl -notmatch '^jdbc:postgresql://(localhost|127\.0\.0\.1)(:\d{1,5})?/[A-Za-z0-9_]+_(dev|test)$') {
        throw '-IncludeProposed refused: SPRING_DATASOURCE_URL must be set in this shell to jdbc:postgresql://localhost or 127.0.0.1 [:port] / <name>_dev or <name>_test, with no query string. Nothing was written.'
    }
    $proposed = @(Get-ChildItem -LiteralPath $proposedDir -File | Where-Object { $_.Name -match $proposedOnly })
    $found = (@($proposed | ForEach-Object { ($_.Name -split '__')[0] } | Sort-Object) -join ',')
    if ($found -ne 'V120,V121') {
        throw "-IncludeProposed refused: expected exactly V120 and V121 in $proposedDir (found: '$found'). Nothing was written."
    }
    foreach ($p in $proposed) {
        $version = ($p.Name -split '__')[0]
        if (@(Get-ChildItem -LiteralPath $source -File | Where-Object { $_.Name -match "^${version}__" }).Count -gt 0) {
            throw "-IncludeProposed refused: $version already exists in db/migration. Use the real one; nothing was written."
        }
    }
}

if (Test-Path $Out) {
    # only ever clear a folder this script made itself (with the same -IncludeProposed setting)
    if (-not (Test-Path $marker)) { throw "Refusing to reuse '$Out': it exists and was not created by this script with the same -IncludeProposed setting. Choose another -Out." }
    Get-ChildItem -LiteralPath $Out -Force | Where-Object { $_.FullName -ne $marker } | Remove-Item -Force
} else {
    New-Item -ItemType Directory -Path $Out | Out-Null
    New-Item -ItemType File -Path $marker | Out-Null
}

$copied = 0; $skipped = @()
Get-ChildItem -LiteralPath $source -File | ForEach-Object {
    if ($_.Name -match $excluded) { $skipped += $_.Name } else { Copy-Item -LiteralPath $_.FullName -Destination $Out; $copied++ }
}
if ($IncludeProposed) {
    foreach ($p in $proposed) { Copy-Item -LiteralPath $p.FullName -Destination $Out; $copied++ }
}

# ---- the guarded launcher --------------------------------------------------------------------------------------------
$launcher = @'
# GENERATED by backend\dev-seed\make-filtered-migrations.ps1. Starts the backend ONLY against a LOCAL _dev/_test database.
# It aborts, starting nothing, unless every check below passes. It prints the effective values and NEVER the password.
$ErrorActionPreference = 'Stop'
function Stop-Unsafe([string]$why) { Write-Host "REFUSING to start the backend: $why" -ForegroundColor Red; exit 1 }

# 1. the database must be a local *_dev / *_test one (the URL itself is not echoed on failure: it could carry a credential)
$url = $env:SPRING_DATASOURCE_URL
if ([string]::IsNullOrWhiteSpace($url)) {
    Stop-Unsafe 'SPRING_DATASOURCE_URL is not set. The backend would silently fall back to the shared Neon settings in application-local.yml.'
}
if ($url -notmatch '^jdbc:postgresql://(localhost|127\.0\.0\.1)(:\d{1,5})?/[A-Za-z0-9_]+_(dev|test)$') {
    Stop-Unsafe 'SPRING_DATASOURCE_URL must be jdbc:postgresql://localhost or 127.0.0.1 [:port] / <name>_dev or <name>_test, with no query string.'
}

# 2. application-local.yml (the Neon settings) must be kept out of the configuration
$import = $env:SPRING_CONFIG_IMPORT
if ([string]::IsNullOrWhiteSpace($import)) {
    Stop-Unsafe 'SPRING_CONFIG_IMPORT is not set. Without it application.yml imports application-local.yml (the shared Neon database, API keys).'
}
if ($import -match 'application-local') {
    Stop-Unsafe 'SPRING_CONFIG_IMPORT names application-local, which is exactly what must NOT be imported.'
}

# 3. the rest of the local setup
if ([string]::IsNullOrWhiteSpace($env:SPRING_DATASOURCE_USERNAME)) { Stop-Unsafe 'SPRING_DATASOURCE_USERNAME is not set.' }
if ([string]::IsNullOrEmpty($env:SPRING_DATASOURCE_PASSWORD))      { Stop-Unsafe 'SPRING_DATASOURCE_PASSWORD is not set.' }
if (($env:JWT_SECRET -as [string]).Length -lt 32)                  { Stop-Unsafe 'JWT_SECRET must be set to a string of at least 32 characters.' }
if ($env:APP_AI_ENABLED -ne 'false')                               { Stop-Unsafe 'APP_AI_ENABLED must be "false": this database has no AI tables.' }
$loc = $env:SPRING_FLYWAY_LOCATIONS
if ([string]::IsNullOrWhiteSpace($loc) -or -not $loc.StartsWith('filesystem:')) {
    Stop-Unsafe 'SPRING_FLYWAY_LOCATIONS must be set to filesystem:<the filtered migrations folder>.'
}
if (-not (Test-Path -LiteralPath $loc.Substring('filesystem:'.Length))) {
    Stop-Unsafe 'SPRING_FLYWAY_LOCATIONS points at a folder that does not exist.'
}

# 4. show what will actually be used (no password, no secret)
Write-Host ''
Write-Host 'Starting the NForce Sync backend with:' -ForegroundColor Green
Write-Host "  database      : $url"
Write-Host "  db user       : $($env:SPRING_DATASOURCE_USERNAME)"
Write-Host '  db password   : (set, not shown)'
Write-Host "  JWT secret    : (set, $($env:JWT_SECRET.Length) characters, not shown)"
Write-Host "  flyway folder : $loc"
Write-Host "  config import : $import"
Write-Host "  AI assistant  : disabled"
Write-Host ''
Write-Host 'Confirm the Flyway log line "Database: jdbc:postgresql://localhost..." names the database above; if it does not, stop at once.'
Write-Host 'Do NOT create users or use "forgot password" in this session: EmailService calls api.resend.com (with no API key, so nothing' -ForegroundColor Yellow
Write-Host 'is delivered, but the request still leaves this machine).' -ForegroundColor Yellow
Write-Host ''

Set-Location -LiteralPath '__BACKEND_DIR__'
& .\mvnw.cmd spring-boot:run '-Dspring-boot.run.jvmArguments=-Xmx512m'
'@
$launcher = $launcher.Replace('__BACKEND_DIR__', (Join-Path $repo 'backend'))
Set-Content -LiteralPath $StartScript -Value $launcher -Encoding UTF8

Write-Host "Filtered migrations written to: $Out"
Write-Host "  copied $copied file(s) in total (db/migration, V119 included$(if ($IncludeProposed) { '; plus the PROPOSED V120 and V121 from db-proposed' }))"
if ($IncludeProposed) {
    Write-Host '  PROPOSED migrations included (local only): an existing nforce_dev at Flyway version 119 will migrate up to 121 on the next start of the backend.' -ForegroundColor Yellow
}
Write-Host "  left out (need pgvector): $($skipped -join ', ')"
Write-Host "Guarded launcher written to: $StartScript"
Write-Host ''
Write-Host 'NEXT, in YOUR OWN terminal: set ALL SEVEN of these in that shell (fill in the <...> values), then run ONLY the launcher.'
Write-Host '  $env:SPRING_DATASOURCE_URL      = "jdbc:postgresql://localhost:5432/nforce_dev"'
Write-Host '  $env:SPRING_DATASOURCE_USERNAME = "<your local user>"'
Write-Host '  $env:SPRING_DATASOURCE_PASSWORD = "<your local password>"'
Write-Host '  $env:JWT_SECRET                 = "<any local string of 32+ characters>"'
Write-Host '  $env:APP_AI_ENABLED             = "false"'
Write-Host "  `$env:SPRING_FLYWAY_LOCATIONS    = `"filesystem:$Out`""
Write-Host '  $env:SPRING_CONFIG_IMPORT       = "optional:file:./no-such-file.yml"'
Write-Host ''
Write-Host "Then run:  powershell -File `"$StartScript`""
Write-Host 'Do NOT start the backend any other way (not mvnw directly): only the launcher checks that it points at a local _dev/_test database.'
