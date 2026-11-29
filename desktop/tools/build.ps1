$ErrorActionPreference = "Stop"
$Root = Resolve-Path "$PSScriptRoot\..\.."
$Jdk = $env:JAVA_HOME
if (-not $Jdk -or -not (Test-Path "$Jdk\bin\javac.exe")) {
  throw "Set JAVA_HOME to a JDK 17 installation."
}
& "$Root\compose-prototype\gradlew.bat" -p "$Root\desktop" jar
if ($LASTEXITCODE -ne 0) { throw "Desktop build failed ($LASTEXITCODE)." }
