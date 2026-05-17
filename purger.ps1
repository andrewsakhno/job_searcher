#Requires -Version 5.1
<#
.SYNOPSIS
    Deletes job_postings rows older than 2 months (by discovered_at).
.PARAMETER Host
    Postgres host (default: localhost)
.PARAMETER Port
    Postgres port (default: 5432)
.PARAMETER Database
    Database name (default: jobsearcher)
.PARAMETER User
    Database user (default: jobsearcher)
.PARAMETER Password
    Database password — falls back to $env:DB_PASSWORD, then "jobsearcher"
.PARAMETER DryRun
    Print how many rows would be deleted without actually deleting them.
#>
param(
    [string] $Host     = "localhost",
    [int]    $Port     = 5432,
    [string] $Database = "jobsearcher",
    [string] $User     = "jobsearcher",
    [string] $Password = "jobsearcher",
    [switch] $DryRun
)


# psql must be on PATH (comes with PostgreSQL client tools or the postgres Docker image)
$psqlCmd = Get-Command psql -ErrorAction SilentlyContinue
if (-not $psqlCmd) {
    Write-Error "psql not found on PATH. Install PostgreSQL client tools or run this script inside the container."
    exit 1
}
$psql = $psqlCmd.Source

$env:PGPASSWORD = $Password

$cutoff = (Get-Date).AddMonths(-2).ToString("yyyy-MM-dd HH:mm:ss")

$countSql  = "SELECT COUNT(*) FROM job_postings WHERE discovered_at < '$cutoff';"
$deleteSql = "DELETE FROM job_postings WHERE discovered_at < '$cutoff'; SELECT ROW_COUNT();"

$psqlArgs = @("-h", $Host, "-p", $Port, "-U", $User, "-d", $Database, "-t", "-c")

Write-Host "Cutoff: $cutoff"

if ($DryRun) {
    $count = & $psql @psqlArgs $countSql 2>&1 | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" }
    Write-Host "[DRY RUN] Rows that would be deleted: $count"
} else {
    $deleteSql = "DELETE FROM job_postings WHERE discovered_at < '$cutoff';"
    $result = & $psql @psqlArgs $deleteSql 2>&1
    if ($LASTEXITCODE -ne 0) {
        Write-Error "psql failed:`n$result"
        exit 1
    }
    # psql prints "DELETE N" on success
    $match = ($result | Select-String -Pattern "DELETE\s+(\d+)")
    $deleted = if ($match) { $match.Matches[0].Groups[1].Value } else { "?" }
    Write-Host "Deleted $deleted row(s) older than 2 months."
}

$env:PGPASSWORD = ""
