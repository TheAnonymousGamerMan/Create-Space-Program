# Run from the repository root. Use a separate client with no user saves or settings.
$ErrorActionPreference = 'Stop'
$project = New-Item -ItemType Directory -Path (Join-Path $env:TEMP ("spacemod-corner-" + [guid]::NewGuid()))
Copy-Item -Path src,libs,gradle,build.gradle,settings.gradle,gradle.properties -Destination $project.FullName -Recurse
$client = Join-Path $project.FullName 'src/main/java/com/spacemod/client'
Copy-Item tools/shader-tests/CornerOcclusionTest.java (Join-Path $client 'corner')
$file = Join-Path $client 'SpaceModClient.java'
$source = [IO.File]::ReadAllText($file)
$hook = 'NeoForge.EVENT_BUS.addListener(MousePacing::register);'
if (!$source.Contains($hook)) { throw 'Cannot find client registration hook' }
[IO.File]::WriteAllText($file, $source.Replace($hook, $hook + ' NeoForge.EVENT_BUS.addListener(com.spacemod.client.corner.CornerOcclusionTest::tick);'))
$log = Join-Path $project.FullName 'smoke.log'
Write-Output "Isolated client log $log"
& .\gradlew.bat --offline --console=plain -p $project.FullName runClient2 *> $log
if ($LASTEXITCODE -or !(Select-String -Path $log -Pattern 'CORNER_TEST_OK')) {
    Get-Content $log -Tail 28
    throw 'Corner test failed'
}
if (!(Select-String -Path $log -SimpleMatch '[tracking] Preloaded 4 ship classes in ' | Where-Object Line -Match 'and 3 render classes')) {
    throw 'Sable client classes did not preload during client setup'
}
if (!(Select-String -Path $log -SimpleMatch '[sky texture] Prepared gas giant clouds')) {
    throw 'Gas giant cloud pixels were not prepared during client setup'
}
(Select-String -Path $log -Pattern 'CORNER_TEST_OK|\[tracking\] Preloaded|\[sky texture\] Prepared gas giant clouds').Line
