param([switch]$UpdateKey, [switch]$UpdateMySql, [switch]$SQLite)

$ErrorActionPreference = 'Stop'
$keyDir = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'AgentMemory'
$keyPath = Join-Path $keyDir 'deepseek.dpapi'
$projectKeyPath = Join-Path $PSScriptRoot '.local\deepseek.properties'
$previousKey = $env:DEEPSEEK_API_KEY
$mysqlPath = Join-Path $keyDir 'mysql.xml'
$previousUser = $env:SPRING_DATASOURCE_USERNAME
$previousPassword = $env:SPRING_DATASOURCE_PASSWORD

Push-Location $PSScriptRoot
try {
    if (!(Test-Path -LiteralPath 'target/agent-memory.jar')) {
        & .\mvnw.cmd -B -ntp package
        if ($LASTEXITCODE -ne 0) { throw 'Maven package failed.' }
    }

    if ($UpdateKey -or (!$previousKey -and !(Test-Path -LiteralPath $projectKeyPath))) {
        if ($UpdateKey -or !(Test-Path -LiteralPath $keyPath)) {
            $key = Read-Host 'DeepSeek API key' -AsSecureString
            if ($key.Length -eq 0) { throw 'An API key is required.' }
            if (Test-Path -LiteralPath $projectKeyPath) {
                $value = [Net.NetworkCredential]::new('', $key).Password
                "DEEPSEEK_API_KEY=$value" | Set-Content -LiteralPath $projectKeyPath -Encoding ascii
            } else {
                [void][IO.Directory]::CreateDirectory($keyDir)
                ConvertFrom-SecureString $key | Set-Content -LiteralPath $keyPath -Encoding ascii -NoNewline
            }
        } else {
            $key = Get-Content -LiteralPath $keyPath -Raw | ConvertTo-SecureString
        }
        $env:DEEPSEEK_API_KEY = [Net.NetworkCredential]::new('', $key).Password
        $key.Dispose()
    }
    $database = 'mysql'
    if ($SQLite) {
        $database = 'sqlite'
        $env:SPRING_DATASOURCE_USERNAME = $null
        $env:SPRING_DATASOURCE_PASSWORD = $null
    } elseif ($UpdateMySql -or !$previousPassword) {
        if ($UpdateMySql -or !(Test-Path -LiteralPath $mysqlPath)) {
            $credential = Get-Credential -UserName 'root' -Message 'MySQL localhost:3306 / agent_memory'
            if (!$credential) { throw 'MySQL login cancelled.' }
            [void][IO.Directory]::CreateDirectory($keyDir)
            $credential | Export-Clixml -LiteralPath $mysqlPath
        } else {
            $credential = Import-Clixml -LiteralPath $mysqlPath
        }
        $env:SPRING_DATASOURCE_USERNAME = $credential.UserName
        $env:SPRING_DATASOURCE_PASSWORD = $credential.GetNetworkCredential().Password
    }
    & java -jar target/agent-memory.jar --spring.ai.model.chat=deepseek "--spring.profiles.active=$database"
    if ($LASTEXITCODE -ne 0) { throw 'Agent Memory failed to start.' }
} finally {
    $env:DEEPSEEK_API_KEY = $previousKey
    $env:SPRING_DATASOURCE_USERNAME = $previousUser
    $env:SPRING_DATASOURCE_PASSWORD = $previousPassword
    Pop-Location
}
