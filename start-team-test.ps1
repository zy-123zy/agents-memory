param([ValidateRange(1024, 65535)][int]$Port = 18085)

$ErrorActionPreference = 'Stop'
Push-Location $PSScriptRoot
try {
    if (Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue) {
        throw "Port $Port is already in use."
    }
    if (!(Test-Path -LiteralPath 'target/agent-memory.jar')) {
        & .\mvnw.cmd -B -ntp package
        if ($LASTEXITCODE -ne 0) { throw 'Maven package failed.' }
    }
    $root = (New-Item -ItemType Directory -Path "target/team-test-$([guid]::NewGuid().ToString('N'))").FullName
    $web = (New-Item -ItemType Directory -Path (Join-Path $root 'web')).FullName
    $uri = ([uri]($web + [IO.Path]::DirectorySeparatorChar)).AbsoluteUri
    $jar = Join-Path $root 'agent-memory.jar'
    Copy-Item -LiteralPath 'target/agent-memory.jar' -Destination $jar
    $owner = [guid]::NewGuid().ToString('N')
    $bob = [guid]::NewGuid().ToString('N')
    $carol = [guid]::NewGuid().ToString('N')
    $base = "http://127.0.0.1:$Port"
    $previousKeys = $env:MEMORY_USER_KEYS
    try {
        $env:MEMORY_USER_KEYS = "atlas-owner=$owner,atlas-bob=$bob,atlas-carol=$carol"
        $launch = @{
            FilePath = (Get-Command java.exe).Source
            ArgumentList = @('-jar', ('"' + $jar + '"'), '--spring.profiles.active=sqlite', '--server.address=127.0.0.1',
                "--server.port=$Port", ('"--spring.datasource.url=jdbc:sqlite:' + "$root/demo.db?foreign_keys=on&busy_timeout=5000" + '"'),
                '--spring.ai.model.chat=deepseek', '--spring.ai.deepseek.chat.options.model=deepseek-flash',
                '--memory.vector.enabled=false', '--memory.worker.enabled=true', '--memory.worker.poll-ms=350',
                "--spring.web.resources.static-locations=classpath:/static/,$uri")
            WindowStyle = 'Hidden'
            PassThru = $true
            RedirectStandardOutput = Join-Path $root 'server.log'
            RedirectStandardError = Join-Path $root 'error.log'
        }
        $app = Start-Process @launch
    } finally {
        $env:MEMORY_USER_KEYS = $previousKeys
    }

    function Invoke-TeamTestApi($method, $path, $key, $payload = $null) {
        $request = @{Method = $method; Uri = "$base$path"; Headers = @{'X-User-Key' = $key}; TimeoutSec = 20}
        if ($null -ne $payload) {
            $request.ContentType = 'application/json; charset=utf-8'
            $request.Body = ConvertTo-Json -InputObject $payload -Compress
        }
        Invoke-RestMethod @request
    }

    try {
        $ready = $false
        for ($i = 0; $i -lt 40; $i++) {
            if ($app.HasExited) { break }
            try {
                if ((Invoke-RestMethod "$base/health" -TimeoutSec 2) -eq 'ok') { $ready = $true; break }
            } catch {}
            Start-Sleep -Milliseconds 500
        }
        if (!$ready) { throw "Demo could not start. Logs are in $root." }

        $teams = @{}
        $readers = @(
            @{name = 'A'; user = 'atlas-bob'; key = $bob; days = 14},
            @{name = 'B'; user = 'atlas-carol'; key = $carol; days = 30}
        )
        foreach ($reader in $readers) {
            $team = Invoke-TeamTestApi Post /teams $owner @{name = $reader.name}
            $path = "/teams/$($team.id)"
            Invoke-TeamTestApi Put "$path/members/$($reader.user)" $owner @{role = 'member'} | Out-Null
            $agent = Invoke-TeamTestApi Post "$path/agents" $owner @{name = 'Builder'}
            $task = Invoke-TeamTestApi Post "$path/tasks" $owner @{name = 'Release'; agentId = $agent.id}
            $binding = @{title = 'Atlas'; teamId = $team.id; agentId = $agent.id; taskId = $task.id}
            $origin = Invoke-TeamTestApi Post /sessions $owner $binding
            $session = Invoke-TeamTestApi Post /sessions $reader.key $binding
            $message = Invoke-TeamTestApi Post "/sessions/$($origin.id)/messages" $owner @{
                id = 'retention-rule'; role = 'user'; content = "Atlas 的回归报告保留 $($reader.days) 天。"
            }
            $rule = $null
            for ($attempt = 0; $attempt -lt 60; $attempt++) {
                $rules = Invoke-TeamTestApi Get "$path/assets" $owner
                $rule = $rules | Where-Object { $_.value -match "$($reader.days)\s*天" -and $_.active } | Select-Object -First 1
                if ($rule) { break }
                Start-Sleep -Seconds 1
            }
            if (!$rule) { throw "DeepSeek did not extract the Atlas rule for team $($reader.name). Logs are in $root." }
            $id = $rule.memoryId
            $assetPath = "$path/assets/$id"
            $grantPath = "$assetPath/grants/$($reader.user)"
            Invoke-TeamTestApi Put "$assetPath/visibility" $owner @{visibility = 'restricted'} | Out-Null
            Invoke-TeamTestApi Put $grantPath $owner | Out-Null
            Invoke-TeamTestApi Put "$path/agents/$($agent.id)/assets/$id" $owner | Out-Null
            $teams[$reader.name] = @{sessionId = $session.id; memoryId = $id; sourceSeq = $message.seq
                key = $reader.key; grantPath = $grantPath}
        }
        $fixture = ConvertTo-Json -InputObject @{ownerKey = $owner; teams = $teams} -Depth 5
        [IO.File]::WriteAllText((Join-Path $web 'team-test-local.json'), $fixture)
        Write-Output "$base/team-test.html"
    } catch {
        if (!$app.HasExited) { Stop-Process -Id $app.Id }
        throw
    }
} finally {
    Pop-Location
}
