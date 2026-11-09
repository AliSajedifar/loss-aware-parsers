param([string[]]$Fixture=@('positive'),[Parameter(Mandatory=$true)][string]$Distribution,[string]$WslUser,[ValidateRange(1,2)][int]$Repeat=1,[switch]$SkipBuild,[switch]$CheckReassembly,[switch]$CheckBundle,[string]$OutputRoot,[string]$ResultJson)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $root
$arguments=@('scripts/run_fixture.py')+$Fixture+@('--distribution',$Distribution,'--repeat',"$Repeat")
if($WslUser){$arguments+=@('--wsl-user',$WslUser)}
if($SkipBuild){$arguments+='--skip-build'}
if($CheckReassembly){$arguments+='--check-reassembly'}
if($CheckBundle){$arguments+='--check-bundle'}
if($OutputRoot){$arguments+=@('--output-root',$OutputRoot)}
if($ResultJson){$arguments+=@('--result-json',$ResultJson)}
& python @arguments
exit $LASTEXITCODE
