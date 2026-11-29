$ErrorActionPreference = 'Stop'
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

    & mvn -q -DskipTests compile
    if ($LASTEXITCODE -ne 0) { throw 'Maven compilation failed.' }

    # Locate Maven's local repository and add Jackson, which AirportLayout uses.
    $mavenCommand = Get-Command mvn -ErrorAction Stop
    $mavenHome = Split-Path (Split-Path $mavenCommand.Source -Parent) -Parent
    $repositoryCandidates = @(
        (Join-Path $mavenHome 'repository'),
        (Join-Path $env:USERPROFILE '.m2\repository')
    )
    $jacksonVersion = '2.18.6'
    $jacksonJars = @()
    foreach ($artifact in @('jackson-databind', 'jackson-core', 'jackson-annotations')) {
        $relativeJar = "com\fasterxml\jackson\core\$artifact\$jacksonVersion\$artifact-$jacksonVersion.jar"
        $jar = $repositoryCandidates | ForEach-Object { Join-Path $_ $relativeJar } | Where-Object { Test-Path $_ } | Select-Object -First 1
        if (-not $jar) { throw "Missing dependency $artifact $jacksonVersion. Run 'mvn compile' with network access, then retry." }
        $jacksonJars += $jar
    }

    $runtimeClasspath = (@((Join-Path $PSScriptRoot 'target\classes')) + $jacksonJars) -join ';'
    & java -cp $runtimeClasspath mia.parking.gui.ParkingDashboardApp
} finally { Pop-Location }
