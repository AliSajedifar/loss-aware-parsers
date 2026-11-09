param([Parameter(Mandatory=$true)][string]$Distribution, [string]$WslUser)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $root
$sdk=Join-Path $root '.tools/go1.27.1'
$receipt=Join-Path $root '.tools/go1.27.1-receipt.json'
$wslArgs=@('-d',$Distribution)
if($WslUser){$wslArgs+=@('-u',$WslUser)}
$wslArgs+=@('--exec')
$linuxRoot=(& wsl @wslArgs wslpath -a $root).Trim()
if($LASTEXITCODE -ne 0){throw 'Cannot map project into WSL'}
if(Test-Path -LiteralPath $sdk){
 if(-not (Test-Path -LiteralPath $receipt)){throw 'Existing SDK has no verification receipt; refusing to overwrite'}
 $saved=Get-Content -Raw -LiteralPath $receipt | ConvertFrom-Json
 if((Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $sdk 'go/bin/go')).Hash.ToLowerInvariant() -ne $saved.go_binary_sha256){throw 'Installed go binary differs from verified receipt'}
}else{
 New-Item -ItemType Directory -Force '.tools/archives' | Out-Null
 $metadata=Join-Path $root '.tools/archives/official-releases.json'
 Invoke-WebRequest -Uri 'https://go.dev/dl/?mode=json&include=all' -OutFile $metadata
 $releases=Get-Content -Raw -LiteralPath $metadata | ConvertFrom-Json
 $file=($releases | Where-Object version -eq 'go1.27.1').files | Where-Object filename -eq 'go1.27.1.linux-amd64.tar.gz'
 if(@($file).Count -ne 1){throw 'Exact release unavailable in official metadata'}
 $archive=Join-Path $root ('.tools/archives/'+$file.filename)
 if(-not (Test-Path -LiteralPath $archive)){Invoke-WebRequest -Uri ('https://go.dev/dl/'+$file.filename) -OutFile $archive}
 $actual=(Get-FileHash -Algorithm SHA256 -LiteralPath $archive).Hash.ToLowerInvariant()
 if($actual -ne $file.sha256 -or (Get-Item -LiteralPath $archive).Length -ne $file.size){throw 'Archive SHA-256/size differs from official metadata; retained without extraction'}
 & wsl @wslArgs mkdir -- "$linuxRoot/.tools/go1.27.1"
 if($LASTEXITCODE -ne 0){throw 'Fresh SDK directory creation failed'}
 & wsl @wslArgs tar -xzf "$linuxRoot/.tools/archives/$($file.filename)" -C "$linuxRoot/.tools/go1.27.1"
 if($LASTEXITCODE -ne 0){throw 'SDK extraction failed; existing directory retained'}
 $saved=[ordered]@{version='go1.27.1';platform='linux/amd64';archive_url=('https://go.dev/dl/'+$file.filename);metadata_url='https://go.dev/dl/?mode=json&include=all';archive_sha256=$actual;archive_bytes=$file.size;go_binary_sha256=(Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $sdk 'go/bin/go')).Hash.ToLowerInvariant()}
 [System.IO.File]::WriteAllText($receipt, ($saved | ConvertTo-Json), [System.Text.UTF8Encoding]::new($false))
}
& wsl @wslArgs env GOTOOLCHAIN=local "$linuxRoot/.tools/go1.27.1/go/bin/go" version
if($LASTEXITCODE -ne 0){throw 'Verified toolchain execution failed'}
