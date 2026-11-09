param([string]$EvidenceDirectory)
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$e=if($EvidenceDirectory){[IO.Path]::GetFullPath($EvidenceDirectory)}else{Join-Path $root ('target/guard-controls-'+[guid]::NewGuid().ToString('N'))}
New-Item -ItemType Directory -Force $e | Out-Null
. (Join-Path $root 'scripts/run-bounded.ps1') -Project $root -Output (Join-Path $e 'loader') -LoadLauncherOnly
$rows=@()
$observer=[R3BoundedLauncher+WorkObserver]::new('expected')
function Record([string]$attempt,[long]$pass,[long]$seq,[long]$done,[long]$global){(@('R14_WORK_V1',$attempt,$pass,'test',$seq,$done,-1,$global,[DateTime]::UtcNow.ToString('o'),'WORK',0,0,0,0,0,0) -join "`t")+"`n"}
if(-not $observer.Accept((Record 'expected' 1 1 10 10))){throw 'Initial real work rejected'}
if($observer.Accept((Record 'expected' 1 2 10 10))){throw 'Repeated work accepted'}
if($observer.Accept((Record 'other' 1 100 100 100))){throw 'Wrong attempt accepted'}
if($observer.Accept((Record 'expected' 1 3 9 11))){throw 'Regressing pass accepted'}
if($observer.Accept((Record 'expected' 2 3 0 10))){throw 'New empty phase accepted'}
if(-not $observer.Accept((Record 'expected' 2 4 1 11))){throw 'Actual new-phase work rejected'}
$rows+=@{case='observer-replay-regression-attempt-new-phase';result='PASS'}
foreach($case in @(
    @{name='unobserved-long-interval'; now=999999999L; last=0L; since=-1L; harmful=$false; cancel=$false; fail=$false; expected='SILENCE_INCONCLUSIVE'},
    @{name='pressure-duration-not-yet-sustained'; now=9000L; last=0L; since=0L; harmful=$true; cancel=$false; fail=$false; expected='SILENCE_INCONCLUSIVE'},
    @{name='measured-sustained-pressure'; now=11001L; last=11000L; since=0L; harmful=$true; cancel=$false; fail=$false; expected='HOST_PRESSURE_UNPUBLISHED_STOP'},
    @{name='explicit-cancel'; now=1L; last=0L; since=-1L; harmful=$false; cancel=$true; fail=$false; expected='EXPLICIT_OWNED_CANCELLATION'},
    @{name='actual-failure'; now=1L; last=0L; since=-1L; harmful=$false; cancel=$false; fail=$true; expected='TERMINAL_ERROR'}
)){
 $actual=[R3BoundedLauncher]::GuardDecision($case.now,$case.last,1000,$case.since,$case.harmful,$case.cancel,$case.fail)
 if($actual -ne $case.expected){throw ('Wrong guard decision: '+$case.name)}
 $rows += @{case=$case.name;result=$actual;fake_clock=$true}
}
$java=(Get-Command java).Source
# Short controlled real process remains alive beyond the diagnostic interval and exits itself.
$driver=Join-Path $e 'GuardProbe.java'
@'
public class GuardProbe {
 public static void main(String[] args)throws Exception {
  if(args[0].equals("fail"))System.exit(7);
  if(args[0].equals("noisy")){System.out.print("D".repeat(3*1048576+123));return;}
  if(args[0].equals("cancel")){
   Process child=new ProcessBuilder(System.getProperty("java.home")+"/bin/java.exe",args[1],"child").inheritIO().start();
   java.nio.file.Files.writeString(java.nio.file.Path.of(args[2]+".child"),Long.toString(child.pid()));
   Thread.sleep(200);java.nio.file.Files.writeString(java.nio.file.Path.of(args[2]),args[3]);
  }
  Thread.sleep(args[0].equals("quiet")?1500:20000);
 }
}
'@ | Set-Content -LiteralPath $driver -Encoding utf8NoBOM
& (Join-Path (Split-Path $java) 'javac.exe') $driver
if($LASTEXITCODE -ne 0){throw 'Probe compile failed'}
foreach($mode in @('quiet','fail','cancel','noisy')){
 $id=[guid]::NewGuid().ToString('N');$work=Join-Path $e ($mode+'.work.tsv');$log=Join-Path $e ($mode+'.log')
 $probeArguments=@('-Xmx64m','-cp',$e,'GuardProbe',$mode,$driver,($work+'.cancel'),$id)
 $actual=[R3BoundedLauncher]::Run($java,$probeArguments,$root,$log,512MB,1000,$id,$work)
 if($mode -eq 'quiet' -and ($actual.ExitCode -ne 0 -or $actual.ProgressEvidence -ne 'SILENCE_INCONCLUSIVE')){throw 'Quiet process falsely terminated'}
 if($mode -eq 'fail' -and $actual.ExitCode -ne 7){throw 'Failure exit lost'}
 if($mode -eq 'cancel' -and ($actual.ExitCode -ne 126 -or $actual.Cause -ne 'EXPLICIT_OWNED_CANCELLATION')){throw 'Scoped cancellation failed'}
 if($mode -eq 'noisy' -and ($actual.ExitCode -ne 0 -or $actual.DiagnosticBytes -lt (3*1048576+123) -or $actual.DiagnosticRotations -ne [math]::Floor($actual.DiagnosticBytes/1048576) -or (Get-Item -LiteralPath $log).Length -ne ($actual.DiagnosticBytes%1048576) -or (Get-Item -LiteralPath ($log+'.previous')).Length -ne 1048576)){throw 'Bounded diagnostic rotation failed'}
 if($mode -eq 'cancel'){
  $childId=[int](Get-Content -LiteralPath ($work+'.cancel.child'))
  $childProcess=Get-Process -Id $childId -ErrorAction SilentlyContinue
  if($childProcess -and -not $childProcess.WaitForExit(5000)){throw 'Owned child survived job cancellation'}
 }
 $rows+=@{case=$mode;result=$actual}
}
$rows | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $e 'guard-results.json') -Encoding utf8NoBOM
Write-Output 'Guard controls passed: fake-clock decisions and short owned processes.'
