; Instalador de SYNCO Receptor (Inno Setup 6).
; Se instala para el usuario actual (sin pedir administrador) en %LOCALAPPDATA%\Programs\SYNCO,
; así el botón «Actualizar» del receptor puede reemplazar el .exe igual que en la versión portable.
; CI: iscc /DMyVersion=<n> /DMyExe=<ruta al exe> /O<carpeta> installer\synco.iss

#ifndef MyVersion
  #define MyVersion "0"
#endif
#ifndef MyExe
  #define MyExe "..\out\SYNCO-Receptor.exe"
#endif

[Setup]
AppId={{6F1C2B7A-3E54-4B9D-9C1A-5A0E7D2F8B31}
AppName=SYNCO Receptor
AppVersion={#MyVersion}
AppVerName=SYNCO Receptor V{#MyVersion}
AppPublisher=SYNCO
DefaultDirName={localappdata}\Programs\SYNCO
DefaultGroupName=SYNCO
DisableProgramGroupPage=yes
DisableDirPage=auto
PrivilegesRequired=lowest
OutputBaseFilename=SYNCO-Instalador
SetupIconFile=..\server\src\synco.ico
UninstallDisplayIcon={app}\SYNCO-Receptor.exe
UninstallDisplayName=SYNCO Receptor
Compression=lzma2
SolidCompression=yes
WizardStyle=modern
CloseApplications=force
RestartApplications=no

[Languages]
Name: "es"; MessagesFile: "compiler:Languages\Spanish.isl"

[Tasks]
Name: "desktopicon"; Description: "Crear un acceso directo en el Escritorio"; GroupDescription: "Accesos directos:"
Name: "autostart"; Description: "Abrir SYNCO al iniciar Windows (queda en la bandeja)"; GroupDescription: "Inicio:"
Name: "firewall"; Description: "Permitir SYNCO en el firewall de Windows (pide permiso de administrador)"; GroupDescription: "Red:"

[Files]
Source: "{#MyExe}"; DestDir: "{app}"; DestName: "SYNCO-Receptor.exe"; Flags: ignoreversion

[Icons]
Name: "{userprograms}\SYNCO"; Filename: "{app}\SYNCO-Receptor.exe"
Name: "{userdesktop}\SYNCO"; Filename: "{app}\SYNCO-Receptor.exe"; Tasks: desktopicon

[Registry]
; Mismo valor que escribe el receptor al tildar «Iniciar con Windows».
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "SYNCO"; ValueData: """{app}\SYNCO-Receptor.exe"" --bandeja"; Tasks: autostart; Flags: uninsdeletevalue

[Run]
Filename: "{sys}\netsh.exe"; Parameters: "advfirewall firewall add rule name=""SYNCO"" dir=in action=allow program=""{app}\SYNCO-Receptor.exe"" enable=yes profile=private,domain"; Verb: "runas"; Flags: shellexec runhidden waituntilterminated skipifdoesntexist; Tasks: firewall; StatusMsg: "Configurando el firewall…"
Filename: "{app}\SYNCO-Receptor.exe"; Description: "Abrir SYNCO ahora"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "{sys}\taskkill.exe"; Parameters: "/f /im SYNCO-Receptor.exe"; Flags: runhidden; RunOnceId: "CerrarSYNCO"

[UninstallDelete]
Type: filesandordirs; Name: "{app}"
