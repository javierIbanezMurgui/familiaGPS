@echo off
rem Doble clic: configura Tailscale Funnel y arranca el servidor de FamiliaGPS.
rem Opciones: -Reiniciar (reinicia el servidor), -Inicio (arranque automatico al iniciar sesion),
rem          -Escritorio (crea los accesos directos en el escritorio).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0configurar-y-arrancar.ps1" %*
