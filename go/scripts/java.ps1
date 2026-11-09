<#
.SYNOPSIS
Build, test, assemble or validate with the verified Java helper.
.DESCRIPTION
Uses python from the caller's command lookup and locates the helper beside this
script. Facts, Output and a relative GOPARSER_JAVA_DEPS resolve from the caller's
PowerShell filesystem location. Paths are literal; an assembly Output must be
new and need not exist. The caller's location and environment are preserved.
.PARAMETER Action
build or test need no Facts/Output; assemble requires both; validate needs Output.
.PARAMETER Facts
Existing facts directory for assemble, absolute or caller-relative.
.PARAMETER Output
New native directory for assemble, or existing native directory for validate.
.EXAMPLE
& 'C:/source/go/scripts/java.ps1' -Action validate -Output '../runs/example/native'
#>
param([ValidateSet('build','test','assemble','validate')][string]$Action='test', [string]$Facts, [string]$Output)
$ErrorActionPreference='Stop'
$arguments=@((Join-Path $PSScriptRoot 'verified_java.py'),$Action)
if($Action -eq 'assemble'){
 if(-not $Facts -or -not $Output){throw '-Facts and -Output are required'}
 $arguments+=@($Facts,$Output)
}elseif($Action -eq 'validate'){
 if(-not $Output){throw '-Output is required'}
 $arguments+=$Output
}
& python @arguments
exit $LASTEXITCODE
