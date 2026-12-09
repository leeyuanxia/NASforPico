@echo off
chcp 65001 >nul
title HomeNAS - 放行防火墙 8080 端口
echo 正在请求管理员权限放行 Windows 防火墙 TCP 8080 端口...
powershell -NoProfile -Command "Start-Process -FilePath 'netsh' -ArgumentList 'advfirewall firewall add rule name=\"HomeNAS Spatial Cinema 8080\" dir=in action=allow protocol=TCP localport=8080' -Verb RunAs -Wait"
echo.
echo 完成！现在可双击 双击一键启动_HomeNAS.bat 启动服务。
pause
