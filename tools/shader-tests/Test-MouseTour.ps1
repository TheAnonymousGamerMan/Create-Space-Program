# Run from the project root. Only the temporary project opens a test world.
$ErrorActionPreference = 'Stop'
$project = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ("spacemod-tour-" + [guid]::NewGuid()))
Copy-Item -Path src,libs,gradle,build.gradle,settings.gradle,gradle.properties -Destination $project.FullName -Recurse
$client = Join-Path $project.FullName 'src/main/java/com/spacemod/client'
$config = New-Item -ItemType Directory -Path (Join-Path $project.FullName 'run-client2/config') -Force
Set-Content -Path (Join-Path $config.FullName 'sable-common.toml') -Value 'sub_level_tracking_range = 64.0'
Copy-Item tools/shader-tests/MouseTourTest.java $client
$file = Join-Path $client 'SpaceModClient.java'
$hook = 'NeoForge.EVENT_BUS.addListener(MousePacing::register);'
$source = [IO.File]::ReadAllText($file)
if (!$source.Contains($hook)) { throw 'Missing client registration hook' }
[IO.File]::WriteAllText($file, $source.Replace($hook, $hook + ' NeoForge.EVENT_BUS.addListener(MouseTourTest::tick);'))
$log = Join-Path $project.FullName 'tour.log'
Write-Output "Isolated client log $log"
& .\gradlew.bat --offline --console=plain -p $project.FullName runClient2 *> $log
if ($LASTEXITCODE -or !(Select-String -Path $log -Pattern 'MOUSE_TOUR_OK') -or
        !(Select-String -Path $log -Pattern '\[mouse auto\] Ship approach .*arrival') -or
        @(Select-String -Path $log -Pattern '\[mouse\] Mouse test:').Count -ne 3) {
    Get-Content $log -Tail 15
    throw 'Mouse tour failed'
}
(Select-String -Path $log -Pattern 'MOUSE_TOUR_OK|\[mouse auto\]').Line
