# Run from the project root after Gradle has prepared the client classpath.
$ErrorActionPreference = 'Stop'
# Use the same GLSL parser as the copy of Veil shipped in Sable.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$sable = [IO.Compression.ZipFile]::OpenRead((Get-ChildItem libs/sable-*.jar | Select-Object -First 1).FullName)
try {
    $entry = $sable.Entries | Where-Object Name -Like 'veil-neoforge-*.jar' | Select-Object -First 1
    $veil = [IO.Compression.ZipArchive]::new($entry.Open())
    try {
        $parser = $veil.Entries | Where-Object Name -Like 'glsl-processor-*.jar' | Select-Object -First 1
        [IO.Compression.ZipFileExtensions]::ExtractToFile($parser, (Join-Path $PWD 'build/glsl-test.jar'), $true)
    } finally { $veil.Dispose() }
} finally { $sable.Dispose() }
$libs = Get-Content build/moddev/clientLegacyClasspath.txt | Where-Object {$_ -match '\\(lwjgl(-glfw|-opengl)?|fastutil|joml|guava|datafixerupper|commons-lang3|brigadier|logging|slf4j-api|bus|loader)\\' -and $_ -notmatch 'natives-windows-(arm64|x86)' }
$cp = 'build/glsl-test.jar;build/classes/java/main;build/moddev/artifacts/*;' + ($libs -join ';')
$classes = New-Item -ItemType Directory -Force -Path build/shader-tests
javac -proc:none -cp $cp -d $classes.FullName tools/shader-tests/CornerBoundsTest.java tools/shader-tests/CurvedBoundsTest.java tools/shader-tests/CloudGridTest.java
if ($LASTEXITCODE) { exit $LASTEXITCODE }
java -cp "$($classes.FullName);$cp" com.spacemod.client.weather.CloudGridTest
if ($LASTEXITCODE) { exit $LASTEXITCODE }
java -cp "$($classes.FullName);$cp" com.spacemod.client.globe.CurvedBoundsTest
if ($LASTEXITCODE) { exit $LASTEXITCODE }
java -cp "$($classes.FullName);$cp" com.spacemod.client.corner.CornerBoundsTest
if ($LASTEXITCODE) { exit $LASTEXITCODE }
java -cp $cp tools/shader-tests/TerrainShaders.java
exit $LASTEXITCODE
