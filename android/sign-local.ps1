# Windows, CurrentUser DPAPI. Run only from a trusted checkout under the signing account.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$OutputDirectory,
    [switch]$Initialize
)
$ErrorActionPreference='Stop'
$storage=Join-Path $env:LOCALAPPDATA 'RMP\Signing'
$keystore=Join-Path $storage 'RMP.p12'
$passwordFile=Join-Path $storage 'password.dpapi'
$apk=Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-release-unsigned.apk'
$signer=Join-Path $env:ANDROID_HOME 'build-tools\35.0.0\apksigner.bat'
if (!(Test-Path -LiteralPath $apk -PathType Leaf) -or !(Test-Path -LiteralPath $signer)) { throw 'Build assembleRelease and check ANDROID_HOME first.' }
if ($Initialize) {
    if (Test-Path -LiteralPath $storage) { throw 'Existing signing directory. Will not replace its contents.' }
    New-Item -ItemType Directory -Path $storage | Out-Null
    $sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $storage /inheritance:r /grant:r "*${sid}:(OI)(CI)F" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw 'Could not protect key directory.' }
    $bytes=New-Object byte[] 48
    $rng=[Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($bytes)
    $rng.Dispose()
    $secure=ConvertTo-SecureString ([Convert]::ToBase64String($bytes)) -AsPlainText -Force
    [Array]::Clear($bytes,0,$bytes.Length)
    ConvertFrom-SecureString $secure | Set-Content -LiteralPath $passwordFile
} else {
    if (!(Test-Path -LiteralPath $keystore)) { throw 'No signing key. Recover the original key before updating.' }
    $secure=Get-Content -LiteralPath $passwordFile | ConvertTo-SecureString
}
$out=New-Item -ItemType Directory -Path $OutputDirectory -Force
$target=Join-Path $out.FullName 'RMP.apk'
if (Test-Path -LiteralPath $target) { throw 'Destination already exists. Use a fresh directory.' }
try {
    $env:RMP_LOCAL_SECRET=[Net.NetworkCredential]::new('', $secure).Password
    if ($Initialize) {
        & keytool.exe -genkeypair -alias rmp -keyalg RSA -keysize 4096 -validity 15000 -dname 'CN=RMP Android' -storetype PKCS12 -keystore $keystore -storepass:env RMP_LOCAL_SECRET
        if ($LASTEXITCODE -ne 0) { throw 'Key generation failed.' }
    }
    & $signer sign --ks $keystore --ks-key-alias rmp --ks-pass env:RMP_LOCAL_SECRET --out $target $apk
    if ($LASTEXITCODE -ne 0) { throw 'Signature failed.' }
} finally {
    Remove-Item Env:\RMP_LOCAL_SECRET -ErrorAction SilentlyContinue
    $secure.Dispose()
}
& $signer verify --verbose --print-certs $target
if ($LASTEXITCODE -ne 0) { throw 'Verification failed.' }
$hash=(Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
"$hash  RMP.apk" | Set-Content -Encoding ascii -LiteralPath "$target.sha256"
$hash
