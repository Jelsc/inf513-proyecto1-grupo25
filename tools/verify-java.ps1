$ErrorActionPreference = "Stop"

docker compose config --quiet
if ($LASTEXITCODE -ne 0) {
    throw "Docker Compose configuration validation failed."
}

docker compose up -d --build --wait java-api
if ($LASTEXITCODE -ne 0) {
    throw "Java API did not build and become healthy."
}

$published = docker compose port java-api 8080
if ($LASTEXITCODE -ne 0) {
    throw "Could not determine the Java API's published port."
}
$port = ($published -split ":")[-1]
$result = Invoke-RestMethod -Uri "http://127.0.0.1:$port/health/ready"
if ($result.status -ne "ready" -or $result.database -ne "ok") {
    throw "Java API readiness check returned an unexpected response."
}

Write-Output "Java API is ready and connected to local PostgreSQL."
