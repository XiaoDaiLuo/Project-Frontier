@echo off
setlocal
pushd "%~dp0" || exit /b 1
for /f "tokens=2 delims=:" %%P in ('chcp') do set "FRONTIER_CP=%%P"
chcp 65001 >nul
set "BIN=java.exe"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "BIN=%JAVA_HOME%\bin\java.exe"
if exist "%ProgramFiles%\Java\jdk-21\bin\java.exe" set "BIN=%ProgramFiles%\Java\jdk-21\bin\java.exe"
if defined FRONTIER_JAVA set "BIN=%FRONTIER_JAVA%"
"%BIN%" -Xms32m -Xmx256m -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Djava.net.useSystemProxies=true -jar frontier-setup.jar %*
set "STATUS=%errorlevel%"
if not "%STATUS%"=="0" (
    echo See README-zh.md. This pack needs Java 21.
    if not defined FRONTIER_NO_PAUSE pause
)
if defined FRONTIER_CP chcp %FRONTIER_CP% >nul
popd
exit /b %STATUS%
