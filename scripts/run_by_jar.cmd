@echo off
rem Port: set SERVER_PORT=9090 or pass -- --server.port=9090 (argument takes precedence).
setlocal
set "SCRIPT=%~dp0run_by_jar.sh"
call "%~dp0run_sh.cmd" %*
exit /b %ERRORLEVEL%
