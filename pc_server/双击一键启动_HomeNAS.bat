@echo off
chcp 65001 >nul
title HomeNAS Spatial Cinema - PC Server
cd /d "%~dp0"

echo.
echo ==============================================================
echo   HomeNAS 空间影院 - 电脑端一键启动
echo ==============================================================
echo.

REM Step 1: Ensure Windows Firewall allows inbound TCP port 8080
netsh advfirewall firewall show rule name="HomeNAS Spatial Cinema 8080" >nul 2>&1
if errorlevel 1 (
    echo [1/2] 首次运行：正在尝试放行 Windows 防火墙 TCP 8080 端口...
    netsh advfirewall firewall add rule name="HomeNAS Spatial Cinema 8080" dir=in action=allow protocol=TCP localport=8080 >nul 2>&1
    if errorlevel 1 (
        echo       正在弹出管理员确认框以放行 8080 端口（点击“是”即可，也可稍后手动运行 防火墙放行8080端口.bat）...
        powershell -NoProfile -Command "try { Start-Process -FilePath 'netsh' -ArgumentList 'advfirewall firewall add rule name=\"HomeNAS Spatial Cinema 8080\" dir=in action=allow protocol=TCP localport=8080' -Verb RunAs -Wait } catch {}"
    ) else (
        echo       已放行 TCP 8080 端口！
    )
) else (
    echo [1/2] Windows 防火墙 TCP 8080 端口已放行。
)

REM Step 2: Prefer Python 3 if available; otherwise launch zero-dependency Windows native .NET server!
where python >nul 2>&1
if not errorlevel 1 (
    python -c "import sys; raise SystemExit(0 if sys.version_info.major >= 3 else 1)" >nul 2>&1
    if not errorlevel 1 (
        echo [2/2] 检测到 Python 3，正在启动高速多线程服务端...
        echo.
        python "%~dp0homenas_server.py"
        goto :done
    )
)

where py >nul 2>&1
if not errorlevel 1 (
    py -3 -c "import sys; raise SystemExit(0 if sys.version_info.major >= 3 else 1)" >nul 2>&1
    if not errorlevel 1 (
        echo [2/2] 检测到 Python 3，正在启动高速多线程服务端...
        echo.
        py -3 "%~dp0homenas_server.py"
        goto :done
    )
)

echo [2/2] 未安装 Python，自动切换 Windows 内置零依赖引擎启动...
echo.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0homenas_win_server.ps1"

:done
echo.
pause
