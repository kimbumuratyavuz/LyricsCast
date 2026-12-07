$ErrorActionPreference = 'SilentlyContinue'
[Console]::InputEncoding = [System.Text.Encoding]::UTF8
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8

Add-Type -AssemblyName System.Runtime.WindowsRuntime

$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and
    $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]

function Await-WinRt($WinRtTask, $ResultType) {
    if ($null -eq $WinRtTask) { return $null }
    $asTask = $asTaskGeneric.MakeGenericMethod($ResultType)
    $netTask = $asTask.Invoke($null, @($WinRtTask))
    $netTask.Wait(4000) | Out-Null
    if ($netTask.IsCompleted -and -not $netTask.IsFaulted) {
        return $netTask.Result
    }
    return $null
}

[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager,Windows.Media.Control,ContentType=WindowsRuntime] | Out-Null
[Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties,Windows.Media.Control,ContentType=WindowsRuntime] | Out-Null

$mgr = Await-WinRt ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])

function Get-StatusName($statusEnum) {
    switch ([int]$statusEnum) {
        0 { return "Closed" }
        1 { return "Opened" }
        2 { return "Changing" }
        3 { return "Stopped" }
        4 { return "Playing" }
        5 { return "Paused" }
        default { return "Unknown" }
    }
}

function Get-PreferredSession($manager) {
    if ($null -eq $manager) { return $null }
    $current = $manager.GetCurrentSession()
    if ($null -ne $current) {
        $pb = $current.GetPlaybackInfo()
        if ($null -ne $pb -and [int]$pb.PlaybackStatus -eq 4) {
            return $current
        }
    }
    $sessions = $manager.GetSessions()
    if ($null -ne $sessions) {
        foreach ($s in $sessions) {
            try {
                $pb = $s.GetPlaybackInfo()
                if ($null -ne $pb -and [int]$pb.PlaybackStatus -eq 4) {
                    return $s
                }
            } catch {}
        }
    }
    return $current
}

function Read-MediaState($manager) {
    $nowMs = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
    $session = Get-PreferredSession $manager
    if ($null -eq $session) {
        return @{
            type = "state"
            active = $false
            title = ""
            artist = ""
            album = ""
            sourceApp = ""
            playbackStatus = "Stopped"
            positionMs = 0
            durationMs = 0
            serverTimestampMs = $nowMs
        }
    }

    $props = Await-WinRt ($session.TryGetMediaPropertiesAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionMediaProperties])
    $tl = $session.GetTimelineProperties()
    $pb = $session.GetPlaybackInfo()

    $statusName = if ($null -ne $pb) { Get-StatusName $pb.PlaybackStatus } else { "Unknown" }
    $title = if ($null -ne $props -and $null -ne $props.Title) { [string]$props.Title } else { "" }
    $artist = if ($null -ne $props -and $null -ne $props.Artist) { [string]$props.Artist } else { "" }
    $album = if ($null -ne $props -and $null -ne $props.AlbumTitle) { [string]$props.AlbumTitle } else { "" }
    $sourceApp = if ($null -ne $session.SourceAppUserModelId) { [string]$session.SourceAppUserModelId } else { "" }

    $durationMs = 0
    $posMs = 0
    if ($null -ne $tl) {
        $endMs = [long]$tl.EndTime.TotalMilliseconds
        $startMs = [long]$tl.StartTime.TotalMilliseconds
        if ($endMs -gt $startMs) {
            $durationMs = $endMs - $startMs
        }
        $rawPosMs = [long]($tl.Position.TotalMilliseconds - $startMs)
        if ($rawPosMs -lt 0) { $rawPosMs = 0 }
        $posMs = $rawPosMs

        if ($statusName -eq "Playing" -and $null -ne $tl.LastUpdatedTime) {
            $lastUtc = $tl.LastUpdatedTime.UtcDateTime
            if ($lastUtc.Year -gt 2000) {
                $elapsed = ([DateTime]::UtcNow - $lastUtc).TotalMilliseconds
                if ($elapsed -gt 0 -and $elapsed -lt 14400000) {
                    $posMs = [long]($rawPosMs + $elapsed)
                }
            }
        }
        if ($durationMs -gt 0 -and $posMs -gt $durationMs) {
            $posMs = $durationMs
        }
    }

    return @{
        type = "state"
        active = ($title.Length -gt 0 -or $artist.Length -gt 0)
        title = $title
        artist = $artist
        album = $album
        sourceApp = $sourceApp
        playbackStatus = $statusName
        positionMs = $posMs
        durationMs = $durationMs
        serverTimestampMs = $nowMs
    }
}

function Invoke-MediaCommand($manager, $cmdObj) {
    $session = Get-PreferredSession $manager
    if ($null -eq $session) { return $false }
    $cmd = [string]$cmdObj.cmd
    try {
        switch ($cmd) {
            "play_pause" {
                $res = Await-WinRt ($session.TryTogglePlayPauseAsync()) ([bool])
                return [bool]$res
            }
            "play" {
                $res = Await-WinRt ($session.TryPlayAsync()) ([bool])
                return [bool]$res
            }
            "pause" {
                $res = Await-WinRt ($session.TryPauseAsync()) ([bool])
                return [bool]$res
            }
            "next" {
                $res = Await-WinRt ($session.TrySkipNextAsync()) ([bool])
                return [bool]$res
            }
            "previous" {
                $res = Await-WinRt ($session.TrySkipPreviousAsync()) ([bool])
                return [bool]$res
            }
            "seek" {
                $posMs = [long]$cmdObj.positionMs
                if ($posMs -lt 0) { $posMs = 0 }
                $tl = $session.GetTimelineProperties()
                $startTicks = if ($null -ne $tl) { $tl.StartTime.Ticks } else { 0 }
                $targetTicks = [long]($startTicks + ($posMs * 10000))
                $res = Await-WinRt ($session.TryChangePlaybackPositionAsync($targetTicks)) ([bool])
                return [bool]$res
            }
        }
    } catch {}
    return $false
}

Add-Type -TypeDefinition @"
using System;
using System.Collections.Concurrent;
using System.Threading;
public static class StdinReader {
    public static readonly ConcurrentQueue<string> Lines = new ConcurrentQueue<string>();
    public static volatile bool Closed = false;
    public static void Start() {
        var t = new Thread(() => {
            try {
                string line;
                while ((line = Console.In.ReadLine()) != null) {
                    Lines.Enqueue(line);
                }
            } catch {} finally {
                Closed = true;
            }
        });
        t.IsBackground = true;
        t.Start();
    }
}
"@

[StdinReader]::Start()

$readyMsg = @{ type = "ready"; smtcAvailable = ($null -ne $mgr) } | ConvertTo-Json -Compress
[Console]::Out.WriteLine($readyMsg)
[Console]::Out.Flush()

$lastPoll = [DateTime]::MinValue
$pollIntervalMs = 350

while ($true) {
    $forcePoll = $false
    $line = $null

    while ([StdinReader]::Lines.TryDequeue([ref]$line)) {
        if ($null -eq $line) { continue }
        $trimmed = $line.Trim()
        if ($trimmed.Length -gt 0) {
            try {
                $cmdObj = $trimmed | ConvertFrom-Json
                if ($cmdObj.cmd -eq "quit") { exit 0 }
                $ok = Invoke-MediaCommand $mgr $cmdObj
                $ack = @{ type = "ack"; cmd = $cmdObj.cmd; ok = $ok } | ConvertTo-Json -Compress
                [Console]::Out.WriteLine($ack)
                [Console]::Out.Flush()
                $forcePoll = $true
            } catch {}
        }
    }

    if ([StdinReader]::Closed -and [StdinReader]::Lines.IsEmpty) {
        exit 0
    }

    $now = [DateTime]::UtcNow
    if ($forcePoll -or ($now - $lastPoll).TotalMilliseconds -ge $pollIntervalMs) {
        $lastPoll = $now
        try {
            if ($null -eq $mgr) {
                $mgr = Await-WinRt ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager]::RequestAsync()) ([Windows.Media.Control.GlobalSystemMediaTransportControlsSessionManager])
            }
            $state = Read-MediaState $mgr
            $json = $state | ConvertTo-Json -Compress
            [Console]::Out.WriteLine($json)
            [Console]::Out.Flush()
        } catch {
            $errMsg = @{ type = "error"; message = $_.Exception.Message } | ConvertTo-Json -Compress
            [Console]::Out.WriteLine($errMsg)
            [Console]::Out.Flush()
        }
    }

    Start-Sleep -Milliseconds 60
}
