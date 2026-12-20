@echo off
setlocal
cd /d "%~dp0"

rem Bundled runtime is a full JDK 17 (has javac).
set "JAVA_HOME=%~dp0runtime"
if not exist "%JAVA_HOME%\bin\javac.exe" goto nojdk

set "CORE=%~dp0core\build\libs\core-0.1.0.jar"

echo [build] compiling core + desktop ...
call gradlew.bat :core:jar :desktop:classes :desktop:installDist --console=plain
if errorlevel 1 goto fail

if not exist "%CORE%" goto nocore

echo.
for %%F in ("%CORE%") do echo [OK] %%~tF  %%~zF bytes  %%~nxF
echo.
echo Done. Double-click the start script to play.
pause
exit /b 0

:fail
echo.
echo [FAIL] Build failed. Scroll up for "error:".
pause
exit /b 1

:nocore
echo.
echo [FAIL] Build reported success but jar missing:
echo   %CORE%
pause
exit /b 1

:nojdk
echo.
echo [FAIL] No javac in bundled runtime:
echo   %JAVA_HOME%\bin\javac.exe
pause
exit /b 1