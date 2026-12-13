@echo off
setlocal enabledelayedexpansion
chcp 65001 >nul
REM SkyPlan - instalador para Windows: compila el APK, lo instala por USB y abre la app.
REM Uso:  instalar.bat [fly|msdk5|msdk4] [--check]
cd /d "%~dp0"

set SABOR=fly
set CHECK=0
:args
if "%~1"=="" goto argsdone
if /i "%~1"=="--check" ( set CHECK=1 ) else if /i "%~1"=="fly" ( set SABOR=fly ) else if /i "%~1"=="msdk5" ( set SABOR=msdk5 ) else if /i "%~1"=="msdk4" ( set SABOR=msdk4 ) else ( echo Opcion desconocida: %~1 & exit /b 2 )
shift
goto args
:argsdone
if "%SABOR%"=="fly" set TASK=Fly
if "%SABOR%"=="msdk5" set TASK=Msdk5
if "%SABOR%"=="msdk4" set TASK=Msdk4
set PKG=app.skyplan.%SABOR%
echo == SkyPlan - sabor: %SABOR% ==

where java >nul 2>&1
if errorlevel 1 ( echo [X] No se encontro Java. Instala JDK 17 o superior: https://adoptium.net & goto fin )
echo [OK] Java encontrado

if not defined ANDROID_HOME if defined ANDROID_SDK_ROOT set ANDROID_HOME=%ANDROID_SDK_ROOT%
if not defined ANDROID_HOME if exist "%LOCALAPPDATA%\Android\Sdk" set ANDROID_HOME=%LOCALAPPDATA%\Android\Sdk
if not defined ANDROID_HOME ( echo [X] No se encontro el Android SDK. Instala Android Studio y abrelo una vez: https://developer.android.com/studio & goto fin )
echo [OK] Android SDK: %ANDROID_HOME%
if not exist local.properties (
  set SDKP=%ANDROID_HOME:\=/%
  >local.properties echo sdk.dir=!SDKP!
  echo [OK] local.properties creado
)

if exist "%ANDROID_HOME%\cmdline-tools\latest\bin\sdkmanager.bat" (
  (for /l %%i in (1,1,30) do @echo y) | "%ANDROID_HOME%\cmdline-tools\latest\bin\sdkmanager.bat" --licenses >nul 2>&1
  echo [OK] Licencias del SDK aceptadas
)

set ADB=%ANDROID_HOME%\platform-tools\adb.exe
set DEV=
if exist "%ADB%" (
  for /f "skip=1 tokens=1,2" %%a in ('"%ADB%" devices') do if "%%b"=="device" if not defined DEV set DEV=%%a
)
if defined DEV ( echo [OK] Dispositivo conectado: %DEV% ) else ( echo  - Sin dispositivo USB con depuracion activada: se generara solo el APK en salida\ )

if "%CHECK%"=="1" ( echo == Comprobacion terminada == & goto fin )

echo == Compilando (la primera vez descarga Gradle y dependencias; puede tardar varios minutos) ==
call gradlew.bat --console=plain assemble%TASK%Release
if errorlevel 1 ( echo [X] La compilacion fallo. Si es un sabor con SDK de DJI, prueba: instalar.bat fly & goto fin )

set APK=
for /r "app\build\outputs\apk\%SABOR%\release" %%f in (*.apk) do if not defined APK set APK=%%f
if not defined APK ( echo [X] No se encontro el APK generado & goto fin )
if not exist salida mkdir salida
copy /y "!APK!" "salida\SkyPlan-%SABOR%.apk" >nul
echo [OK] APK listo: salida\SkyPlan-%SABOR%.apk

if defined DEV (
  "%ADB%" -s %DEV% install -r "salida\SkyPlan-%SABOR%.apk"
  if errorlevel 1 ( echo [X] adb no pudo instalar. Acepta el aviso en el dispositivo y repite. & goto fin )
  "%ADB%" -s %DEV% shell monkey -p %PKG% -c android.intent.category.LAUNCHER 1 >nul 2>&1
  echo [OK] Instalado y abierto. Para dejar el icono en la pantalla de inicio usa el boton "Acceso directo" dentro de la app.
) else (
  echo Copia salida\SkyPlan-%SABOR%.apk al telefono o control y abrelo ^(permite "instalar apps desconocidas"^).
)
:fin
pause
