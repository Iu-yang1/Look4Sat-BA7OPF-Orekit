param(
    [string]$JavaHome = $env:JAVA_HOME,
    [string]$GnuBin,
    [switch]$Offline,
    [string[]]$GradleArguments = @()
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$originalAstroArchive = $env:ASTRO_TEST_DATA_ZIP
Push-Location $root
try {
    if ([string]::IsNullOrWhiteSpace($env:ASTRO_TEST_DATA_ZIP)) {
        $archive = @('dist/orekit-full/orekit-data.zip', 'dist/orekit-data/orekit-data.zip',
            'core/data/src/main/assets/astronomy/orekit-data.zip') |
            Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1
        if (!$archive) { throw 'No astronomy fixture is available for the backup regressions.' }
        $env:ASTRO_TEST_DATA_ZIP = (Resolve-Path -LiteralPath $archive).Path
    }
    if (!$IsWindows -and $PSVersionTable.PSEdition -ne 'Desktop') {
        throw 'The host JNI checks currently require Windows and GNU C++.'
    }
    if (!(Test-Path "$JavaHome/bin/java.exe")) { throw 'Provide a JDK through JAVA_HOME or -JavaHome.' }
    if (!$GnuBin) {
        $GnuBin = @('C:/msys64/ucrt64/bin', 'C:/msys64/mingw64/bin', 'H:/tools/msys64/ucrt64/bin') |
            Where-Object { Test-Path "$_/g++.exe" } | Select-Object -First 1
    }
    if (!$GnuBin -or !(Test-Path "$GnuBin/g++.exe")) { throw 'Provide the GNU C++ directory with -GnuBin.' }
    $output = Join-Path $root 'build/release-checks'
    New-Item -ItemType Directory -Force -Path $output | Out-Null
    $manifest = Join-Path $output 'verification.json'
    # A previous success must never survive a failed or interrupted check.
    if (Test-Path $manifest) { Remove-Item -LiteralPath $manifest }
    & python tools/test_release_checks.py
    if ($LASTEXITCODE -ne 0) { throw 'Release wiring or localization checks failed.' }
    $tasks = @(
        ':core:domain:test', '--rerun',
        ':core:data:testDebugUnitTest', '--rerun',
        '--tests', '*Backup*Test', '--tests', '*Ft4*Test', '--tests', '*Jtty*Test',
        '--tests', '*Settings*Test', '--tests', '*Radio*Test', '--tests', '*ControllerTest',
        '--tests', '*SatelliteControlRegressionTest', '--tests', '*IcomLan*Test', '--tests', '*RecordingServiceTest',
        '--tests', '*StationAltitudeTest', '--tests', '*AmSatRepositoryTest',
        '--tests', '*DatabaseRepoTest', '--tests', '*OrekitOrbitEngineTest.sixDigitCatalogNumberPropagatesWithinBundledCoverage',
        '--tests', '*Qso*Test', '--tests', '*Wavelog*Test', '--tests', '*LoTWKeyMaterialTest',
        ':core:presentation:testDebugUnitTest', '--rerun',
        ':feature:ft4:testDebugUnitTest', '--rerun',
        ':feature:jtty:testDebugUnitTest', '--rerun',
        ':feature:settings:testDebugUnitTest', '--rerun',
        ':feature:logbook:testDebugUnitTest', '--rerun',
        ':feature:backup:testDebugUnitTest', '--rerun',
        ':feature:selfcheck:testDebugUnitTest', '--rerun',
        ':feature:map:testDebugUnitTest', '--rerun',
        ':feature:radar:testDebugUnitTest', '--rerun',
        ':core:ft4-native:bundleLibRuntimeToJarDebug', ':app:compileDebugKotlin'
    )
    if ($Offline) { $tasks += '--offline' }
    & ./gradlew.bat @tasks @GradleArguments --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Release Kotlin/Android regressions failed.' }

    $toolchain = '1.98.1-x86_64-pc-windows-gnu'
    $cargoArguments = @('--release', '--locked', '--manifest-path', 'core/ft4-native/rust/Cargo.toml',
        '--target', 'x86_64-pc-windows-gnu', '--target-dir', "$output/rust")
    if ($Offline) { $cargoArguments += '--offline' }
    $oldPath = $env:PATH
    try {
        $env:PATH = "$GnuBin;$oldPath"
        & cargo "+$toolchain" test @cargoArguments | Tee-Object "$output/rust-tests.log"
        if ($LASTEXITCODE -ne 0) { throw 'Rust FT4/JTTY regressions failed.' }
        & cargo "+$toolchain" build @cargoArguments
        if ($LASTEXITCODE -ne 0) { throw 'Host Rust library build failed.' }
    } finally { $env:PATH = $oldPath }

    $catalog = Get-Content gradle/libs.versions.toml -Raw
    if ($catalog -notmatch '(?m)^kotlin\s*=\s*"([^"]+)"') { throw 'Missing Kotlin version.' }
    $kotlinVersion = $Matches[1]
    $cache = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $env:USERPROFILE '.gradle' }
    $stdlib = @(Get-ChildItem "$cache/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/$kotlinVersion" `
        -Recurse -File -Filter "kotlin-stdlib-$kotlinVersion.jar")
    if (!$stdlib.Count) { throw 'The matching Kotlin standard library is not cached.' }
    & ./core/ft4-native/src/test/host/run-rust-jni-host.ps1 -JavaHome $JavaHome -GnuBin $GnuBin `
        -KotlinStdlib $stdlib[0].FullName -OutputDir "$output/jni" `
        -RustLibrary "$output/rust/x86_64-pc-windows-gnu/release/liblook4sat_ft4.a" |
        Tee-Object "$output/jni.log"
    if ($LASTEXITCODE -ne 0) { throw 'Production FT4/JTTY host JNI checks failed.' }

    $results = [ordered]@{}
    foreach ($module in @('core/domain', 'core/data', 'core/presentation', 'feature/ft4', 'feature/jtty',
        'feature/settings', 'feature/logbook', 'feature/backup', 'feature/selfcheck', 'feature/map', 'feature/radar')) {
        $variant = if ($module -eq 'core/domain') { 'test' } else { 'testDebugUnitTest' }
        $reports = @(Get-ChildItem "$module/build/test-results/$variant" -File -Filter 'TEST-*.xml')
        if (!$reports.Count) { throw "Missing reports for $module" }
        $summary = [ordered]@{ tests=0; failures=0; errors=0; skipped=0 }
        foreach ($report in $reports) {
            [xml]$xml = Get-Content $report.FullName -Raw -Encoding UTF8
            foreach ($key in @('tests', 'failures', 'errors', 'skipped')) {
                $summary[$key] += [int]$xml.testsuite.GetAttribute($key)
            }
        }
        if (!$summary.tests -or $summary.failures -or $summary.errors -or $summary.skipped) {
            throw "Incomplete release regression: $module ($($summary | ConvertTo-Json -Compress))"
        }
        $results[$module] = $summary
    }
    $source = (& git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Cannot identify tested source.' }
    $record = [ordered]@{
        sourceCommit=$source
        workingTreeDirty=[bool]((& git status --porcelain) -join '')
        modules=$results
        rustToolchain=$toolchain
        rustTestsPassed=$true
        hostJniFt4=$true
        hostJniJtty=$true
        androidCompilation=$true
        deviceOrRfValidation=$false
    }
    if ($env:CI -eq 'true' -and $record.workingTreeDirty) { throw 'Checks modified tracked release sources.' }
    [IO.File]::WriteAllText($manifest, ($record | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false))
    Write-Output "Release checks passed. Verification: $manifest"
} finally {
    $env:ASTRO_TEST_DATA_ZIP = $originalAstroArchive
    Pop-Location
}
