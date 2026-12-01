$ErrorActionPreference = "Stop"

function Get-CommandVersion([string]$Name, [string[]]$Arguments = @("--version")) {
    $command = Get-Command $Name -ErrorAction SilentlyContinue
    if (-not $command) { return $null }
    try {
        $output = & $command.Source @Arguments 2>&1 | Select-Object -First 2
        return ($output -join " ").Trim()
    } catch { return "Installed; version query unavailable" }
}

$computer = Get-CimInstance Win32_ComputerSystem
$os = Get-CimInstance Win32_OperatingSystem
$cpu = Get-CimInstance Win32_Processor | Select-Object -First 1
$gpus = @(Get-CimInstance Win32_VideoController | ForEach-Object {
    [pscustomobject]@{
        Name = $_.Name
        AdapterRamBytes = if ($_.AdapterRAM) { [uint64]$_.AdapterRAM } else { $null }
        DriverVersion = $_.DriverVersion
    }
})
$drives = @(Get-CimInstance Win32_LogicalDisk -Filter "DriveType=3" | ForEach-Object {
    [pscustomobject]@{
        DeviceID = $_.DeviceID
        SizeBytes = [uint64]$_.Size
        FreeBytes = [uint64]$_.FreeSpace
    }
})
$nvidia = Get-CommandVersion "nvidia-smi" @("--query-gpu=name,memory.total,driver_version", "--format=csv,noheader")
$diagnostic = [pscustomobject]@{
    CollectedAtUtc = (Get-Date).ToUniversalTime().ToString("o")
    Windows = [pscustomobject]@{
        Caption = $os.Caption
        Version = $os.Version
        BuildNumber = $os.BuildNumber
        Architecture = $os.OSArchitecture
    }
    Hardware = [pscustomobject]@{
        Manufacturer = $computer.Manufacturer
        Model = $computer.Model
        TotalPhysicalRamBytes = [uint64]$computer.TotalPhysicalMemory
        CpuName = $cpu.Name
        CpuCores = $cpu.NumberOfCores
        CpuLogicalProcessors = $cpu.NumberOfLogicalProcessors
        Gpus = $gpus
        NvidiaSmi = $nvidia
    }
    Storage = $drives
    Software = [pscustomobject]@{
        LMStudio = [bool](Get-Command "lms" -ErrorAction SilentlyContinue)
        Ollama = [bool](Get-Command "ollama" -ErrorAction SilentlyContinue)
        Tailscale = [bool](Get-Command "tailscale" -ErrorAction SilentlyContinue)
        Git = [bool](Get-Command "git" -ErrorAction SilentlyContinue)
    }
}

$json = $diagnostic | ConvertTo-Json -Depth 6
$path = Join-Path ([Environment]::GetFolderPath("Desktop")) "wasti-nexus-host-diagnostic.json"
$json | Set-Content -Path $path -Encoding UTF8
Write-Host ""
Write-Host "WASTI NEXUS host diagnostic saved to:" -ForegroundColor Green
Write-Host $path
Write-Host ""
Write-Host $json
Write-Host ""
Write-Host "This report excludes serial numbers, IP addresses, usernames and file contents."
