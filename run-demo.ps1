# Team: Yanli Zhang (2026248006), Zhuoyan Zhu (2026248025), Meizhu Pan (2026248067)
param(
    [string]$AirportJson = 'files/config/airport-10000.json',
    [string]$PricingJson = 'files/config/pricing-operations.json',
    [string]$TrafficJson = 'files/config/traffic-scenario.json',
    [ValidateSet('empty', 'normal', 'busy', 'peak', 'warning', 'suspension', 'congestion')]
    [string]$Load
)

$ErrorActionPreference = 'Stop'
$launchArgs = @()
if ($PSBoundParameters.ContainsKey('AirportJson') -or $PSBoundParameters.ContainsKey('PricingJson') -or $PSBoundParameters.ContainsKey('TrafficJson')) {
    if ($Load) { throw 'Choose either a load profile or custom files.' }
    $launchArgs = @($AirportJson, $PricingJson, $TrafficJson)
} elseif ($Load) {
    $launchArgs = @("--load=$Load")
}
Push-Location $PSScriptRoot
try {
    # This project targets Java 25 (see pom.xml). Prefer the installed JDK 25.
    $jdkCandidates = @(
        'C:\Program Files\Java\jdk-25.0.4.1',
        'C:\Program Files\Java\jdk-25'
    )
    $jdkHome = $jdkCandidates | Where-Object { Test-Path (Join-Path $_ 'bin\java.exe') } | Select-Object -First 1
    if (-not $jdkHome) {
        if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
            $jdkHome = $env:JAVA_HOME
        } else {
            throw 'JDK 25 was not found. Install JDK 25 or set JAVA_HOME to its folder.'
        }
    }
    $env:JAVA_HOME = $jdkHome
    $env:PATH = "$(Join-Path $jdkHome 'bin');$env:PATH"

    & mvn -q -DskipTests compile dependency:build-classpath '-Dmdep.outputFile=target/runtime-classpath.txt' '-Dmdep.includeScope=runtime'
    if ($LASTEXITCODE -ne 0) { throw 'Maven compilation failed.' }

    # Maven supplies all runtime libraries, including Java-time JSON support and the MySQL driver.
    $dependencies = (Get-Content -LiteralPath (Join-Path $PSScriptRoot 'target\runtime-classpath.txt') -Raw).Trim()
    $runtimeClasspath = (Join-Path $PSScriptRoot 'target\classes') + ';' + $dependencies
    & java -cp $runtimeClasspath mia.parking.gui.ParkingDashboardApp @launchArgs
    if ($LASTEXITCODE -ne 0) { throw 'The GUI process failed.' }
} finally { Pop-Location }
