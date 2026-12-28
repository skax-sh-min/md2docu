@echo off
rem Port: set SERVER_PORT=9090 or pass -- --server.port=9090 (argument takes precedence).
rem Build without running tests: -b -st or -cb --skip-test.
setlocal
set "SCRIPT=%~dp0run_by_jar.sh"
call "%~dp0run_sh.cmd" %*
exit /b %ERRORLEVEL%
