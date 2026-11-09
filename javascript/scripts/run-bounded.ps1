#requires -Version 7.0
param(
    [string]$Project,
    [string]$Output,
    [string]$InputManifest = 'oracle',
    [switch]$Prepare,
    [string]$SourceRoot,
    [string]$NodeExecutable,
    [switch]$Help,
    [string]$WorkingDirectory,
    [string]$ScratchDirectory,
    [string]$RecoveryDirectory,
    [switch]$Coupling,
    [switch]$Package,
    [ValidateSet('produce','checkpoint','resume','validate','verify-package','estimate','recover')][string]$PackageAction='produce',
    [string]$RetryCause='Owner-authorized retry after controlled interruption',
    [ValidateRange(64,65536)][int]$JavaHeapMiB=768,
    [ValidateRange(64,65536)][int]$NodeHeapMiB=512,
    [ValidateRange(256,131072)][int]$JobMiB=2048,
    [Alias('StallMs')][ValidateRange(1000,2147483646)][int]$ProgressDiagnosticMs=300000,
    [string]$ResourceProfile,
    [switch]$LoadLauncherOnly
)
$ErrorActionPreference = 'Stop'
if ($Help) {
    @'
JsParser source-checkout launcher (Windows, PowerShell 7).
Prepare: -Project <checkout> -Prepare -InputManifest <configuration.json> -SourceRoot <directory> -Output <new-request.json>
Produce: -Project <checkout> -InputManifest <request.json> -Package -Output <new-attempt-directory>
Readback: -Project <checkout> -InputManifest <request.json> -Package -PackageAction verify-package -Output <published-attempt-directory>
Optional: -NodeExecutable <node.exe>, -WorkingDirectory <existing-directory>, -ScratchDirectory <existing-directory>, -ResourceProfile <numeric-json>
Resources: -JavaHeapMiB 768 -NodeHeapMiB 512 -JobMiB 2048 -ProgressDiagnosticMs 300000 (diagnostic interval, not a deadline).
Relative user paths are based on the caller's location. Output parent must exist; published outputs must be inside the checkout.
Build first: mvn -DskipTests compile dependency:build-classpath -DincludeScope=runtime -Dmdep.outputFile=target/runtime-classpath.txt
See docs/USAGE.md. Omitting InputManifest retains the historical oracle fixture route; always provide it for user input.
'@
    return
}
if (!$IsWindows) { throw 'The bounded launcher requires Windows; other platforms are unqualified.' }
if (!$Project -or !$Output) { throw 'Project and Output are required. Use -Help for examples.' }
$projectPath = (Resolve-Path -LiteralPath $Project).Path
$outputPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Output)
if ($InputManifest -ne 'oracle') { $InputManifest = (Resolve-Path -LiteralPath $InputManifest).Path }
if ($Prepare) {
    if ($Package -or $Coupling -or !$SourceRoot -or $InputManifest -eq 'oracle') { throw 'Prepare requires SourceRoot and an explicit configuration InputManifest, without Package or Coupling.' }
    $SourceRoot = (Resolve-Path -LiteralPath $SourceRoot).Path
}
elseif ($SourceRoot) { throw 'SourceRoot is only valid with Prepare. Prepare a request, then pass it with InputManifest for production.' }
if ((Test-Path -LiteralPath $outputPath) -and (!$Package -or $PackageAction -in @('produce','checkpoint'))) { throw 'Output already exists' }
$parentPath = Split-Path -Parent $outputPath
if (-not (Test-Path -LiteralPath $parentPath)) { throw 'Output parent must already exist' }
if (-not $WorkingDirectory) { $WorkingDirectory = $projectPath }
$workingPath = (Resolve-Path -LiteralPath $WorkingDirectory).Path
foreach ($name in @('JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS','NODE_OPTIONS','NODE_PATH','CLASSPATH')) { [Environment]::SetEnvironmentVariable($name,$null,'Process') }
Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.IO;
using System.Collections.Generic;
using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Threading;

public static class R3BoundedLauncher {
    [StructLayout(LayoutKind.Sequential)] struct BasicLimits {
        public long PerProcessUserTimeLimit, PerJobUserTimeLimit;
        public uint LimitFlags;
        public UIntPtr MinimumWorkingSetSize, MaximumWorkingSetSize;
        public uint ActiveProcessLimit;
        public UIntPtr Affinity;
        public uint PriorityClass, SchedulingClass;
    }
    [StructLayout(LayoutKind.Sequential)] struct IoCounters { public ulong ReadOperationCount,WriteOperationCount,OtherOperationCount,ReadTransferCount,WriteTransferCount,OtherTransferCount; }
    [StructLayout(LayoutKind.Sequential)] struct Accounting { public long TotalUserTime,TotalKernelTime,ThisUserTime,ThisKernelTime;public uint TotalPageFaults,TotalProcesses,ActiveProcesses,TerminatedProcesses;public IoCounters Io; }
    [StructLayout(LayoutKind.Sequential)] struct Limits {
        public BasicLimits BasicLimitInformation; public IoCounters IoInfo;
        public UIntPtr ProcessMemoryLimit, JobMemoryLimit, PeakProcessMemoryUsed, PeakJobMemoryUsed;
    }
    [StructLayout(LayoutKind.Sequential,CharSet=CharSet.Unicode)] struct Startup {
        public uint cb; public string lpReserved,lpDesktop,lpTitle;
        public uint dwX,dwY,dwXSize,dwYSize,dwXCountChars,dwYCountChars,dwFillAttribute,dwFlags;
        public ushort wShowWindow,cbReserved2; public IntPtr lpReserved2,hStdInput,hStdOutput,hStdError;
    }
    [StructLayout(LayoutKind.Sequential)] struct ProcessInfo { public IntPtr process,thread; public uint processId,threadId; }
    [StructLayout(LayoutKind.Sequential)] struct Security { public uint length; public IntPtr descriptor; [MarshalAs(UnmanagedType.Bool)] public bool inherit; }
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr CreateJobObject(IntPtr attributes,string name);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool SetInformationJobObject(IntPtr job,int type,ref Limits limits,uint length);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool QueryInformationJobObject(IntPtr job,int type,IntPtr output,uint length,IntPtr returned);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool AssignProcessToJobObject(IntPtr job,IntPtr process);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool TerminateJobObject(IntPtr job,uint code);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool CreateProcess(string application,StringBuilder command,IntPtr processAttributes,IntPtr threadAttributes,bool inherit,uint flags,IntPtr environment,string cwd,ref Startup startup,out ProcessInfo info);
    [DllImport("kernel32.dll",SetLastError=true)] static extern uint ResumeThread(IntPtr thread);
    [DllImport("kernel32.dll",SetLastError=true)] static extern uint WaitForSingleObject(IntPtr handle,uint milliseconds);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool GetExitCodeProcess(IntPtr process,out uint code);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool TerminateProcess(IntPtr process,uint code);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr CreateFile(string name,uint access,uint share,ref Security attributes,uint disposition,uint flags,IntPtr template);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool CreatePipe(out IntPtr read,out IntPtr write,ref Security attributes,uint size);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool SetHandleInformation(IntPtr handle,uint mask,uint flags);
    [DllImport("kernel32.dll",SetLastError=true)] static extern bool ReadFile(IntPtr file,byte[] buffer,uint size,out uint read,IntPtr overlapped);
    sealed class DiagnosticDrain {
        readonly Thread thread;public volatile Exception Failure;public long Bytes,Rotations;
        public DiagnosticDrain(IntPtr pipe,string path){
            thread=new Thread(()=>{FileStream output=null;
                try{output=new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.Read);byte[] buffer=new byte[8192];long size=0;
                    while(true){uint n;if(!ReadFile(pipe,buffer,(uint)buffer.Length,out n,IntPtr.Zero)){if(Marshal.GetLastWin32Error()==109)break;Check(false);}if(n==0)break;
                        int offset=0;while(offset<n){if(size==1048576){output.Dispose();File.Move(path,path+".previous",true);output=new FileStream(path,FileMode.CreateNew,FileAccess.Write,FileShare.Read);size=0;Rotations++;}
                            int count=(int)Math.Min(n-offset,1048576-size);output.Write(buffer,offset,count);offset+=count;size+=count;Bytes+=count;}output.Flush();
                    }
                }catch(Exception e){Failure=e;}finally{if(output!=null)output.Dispose();CloseHandle(pipe);}
            });thread.IsBackground=true;thread.Start();
        }
        public void Finish(){thread.Join();if(Failure!=null)throw new IOException("DIAGNOSTIC_TRANSPORT_FAILED",Failure);}
    }
    public sealed class Measurement {
        public uint ExitCode; public long ElapsedMs, SampledAggregatePeakRssBytes;
        public ulong PeakJobCommittedBytes; public int SamplingIntervalMs=1000;
        public string StartedAt=DateTime.UtcNow.ToString("o"),TerminalAt="";
        public string Status="MEASURED", AggregateCap, Cause="NORMAL_EXIT";
        public ulong InitialAvailablePhysicalBytes,InitialCommitHeadroomBytes,MinimumAvailablePhysicalBytes,MinimumCommitHeadroomBytes;
        public ulong CurrentAvailablePhysicalBytes,CurrentCommitHeadroomBytes;
        public string ClosedRecoverySnapshot="";
        public long ProgressExtensions,ProgressBytesRead,LastWorkDelta,NoProgressMs,DiagnosticBytes,DiagnosticRotations;
        public string LastWorkRecord="",FinalSample="",ProgressEvidence="MISSING_INSTRUMENTATION", SilencePolicy="DIAGNOSTIC_ONLY_NO_TOTAL_DEADLINE";
        public ulong JobReadTransferBytes,JobWriteTransferBytes;
        public Dictionary<string,long> ProcessPeakRssBytes=new Dictionary<string,long>();
    }
    static string Quote(string value) {
        var b=new StringBuilder("\"");int slashes=0;
        foreach(char c in value) { if(c=='\\'){slashes++;continue;}if(c=='\"'){b.Append('\\',slashes*2+1).Append(c);slashes=0;continue;}b.Append('\\',slashes).Append(c);slashes=0; }
        return b.Append('\\',slashes*2).Append('"').ToString();
    }
    static void Check(bool ok) {if(!ok)throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());}
    [StructLayout(LayoutKind.Sequential)] struct Memory { public uint Length, Load; public ulong TotalPhysical,AvailablePhysical,TotalPage,AvailablePage,TotalVirtual,AvailableVirtual,Extended; }
    [DllImport("kernel32.dll")] static extern bool GlobalMemoryStatusEx(ref Memory memory);
    static Memory MemoryNow(){var m=new Memory{Length=(uint)Marshal.SizeOf<Memory>()};Check(GlobalMemoryStatusEx(ref m));return m;}
    // Fixed-size latest-record observation. History/log growth does not increase read cost.
    public sealed class WorkObserver {
        readonly string attempt;long sequence,global;readonly Dictionary<long,long> passes=new Dictionary<long,long>();
        public long BytesRead,LastDelta;public bool Seen;public string LastRecord="",State="";
        public WorkObserver(string attempt){this.attempt=attempt;}
        public bool Accept(string row){
            string[] f=row.Trim().Split('\t');long pass,seq,done,total,all;
            if(f.Length!=16||f[0]!="R14_WORK_V1"||f[1]!=attempt||!long.TryParse(f[2],out pass)||!long.TryParse(f[4],out seq)||!long.TryParse(f[5],out done)||!long.TryParse(f[6],out total)||!long.TryParse(f[7],out all)||pass<1||done<0||total< -1||total>=0&&done>total||seq<=sequence||all<global)return false;
            long previous;passes.TryGetValue(pass,out previous);if(done<previous)return false;
            if(!passes.ContainsKey(pass)&&passes.Count>=16384)throw new IOException("PROGRESS_PASS_CAP");
            Seen=true;sequence=seq;LastRecord=row.Trim();State=f[9];passes[pass]=done;bool advanced=done>previous&&all>global;
            LastDelta=advanced?done-previous:0;global=all;return advanced;
        }
        public bool Read(string path){
            if(!File.Exists(path))return false;
            try{using(var stream=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete)){if(stream.Length>4096)throw new IOException("PROGRESS_RECORD_CAP");byte[] b=new byte[4096];int n=stream.Read(b,0,b.Length);BytesRead+=n;string row=Encoding.UTF8.GetString(b,0,n);if(!row.EndsWith("\n"))return false;return Accept(row);}}
            catch(FileNotFoundException){return false;}
        }
    }
    static void Flush(string log,Measurement result,IntPtr job,WorkObserver observer,long elapsed){
        result.ElapsedMs=elapsed;result.LastWorkRecord=observer.LastRecord;
        IntPtr info=Marshal.AllocHGlobal(Marshal.SizeOf<Limits>());
        try {Check(QueryInformationJobObject(job,9,info,(uint)Marshal.SizeOf<Limits>(),IntPtr.Zero));result.PeakJobCommittedBytes=Marshal.PtrToStructure<Limits>(info).PeakJobMemoryUsed.ToUInt64();}finally{Marshal.FreeHGlobal(info);}
        string path=log+".live.resources.json",tmp=path+".tmp";
        File.WriteAllText(tmp,System.Text.Json.JsonSerializer.Serialize(result,new System.Text.Json.JsonSerializerOptions{IncludeFields=true}));File.Move(tmp,path,true);
    }
    static void Sample(string executable,uint pid,string log,Measurement result){
        string target=log+".terminal-stack.txt";result.FinalSample=target;
        try {var start=new ProcessStartInfo(Path.Combine(Path.GetDirectoryName(executable),"jcmd.exe"),pid+" Thread.print -l"){UseShellExecute=false,CreateNoWindow=true,RedirectStandardOutput=true,RedirectStandardError=true};
            using(var diagnostic=Process.Start(start)){var stdout=diagnostic.StandardOutput.ReadToEndAsync();var stderr=diagnostic.StandardError.ReadToEndAsync();if(!diagnostic.WaitForExit(4000)){diagnostic.Kill();File.WriteAllText(target,"FINAL_STACK_UNAVAILABLE: bounded attach timeout");return;}string value=stdout.GetAwaiter().GetResult()+stderr.GetAwaiter().GetResult();File.WriteAllText(target,value.Length>65536?value.Substring(0,65536):value);}
        }catch(Exception e){File.WriteAllText(target,"FINAL_STACK_UNAVAILABLE: "+e.Message);}
    }
    static void ObserveRecovery(string workFile,Measurement result){
        if(result.ClosedRecoverySnapshot!=""||!workFile.EndsWith(".work.tsv"))return;
        string dir=workFile.Substring(0,workFile.Length-9)+".recovery",marker=Path.Combine(dir,"snapshot.json");
        if(!File.Exists(marker))return;
        using(var json=System.Text.Json.JsonDocument.Parse(File.ReadAllText(marker))){
            string status=json.RootElement.GetProperty("status").GetString();
            if(status!="FROZEN_NATIVE_GRAPH_VALIDATION_PENDING"&&status!="RESOLVED_GRAPH_FINALIZATION_PENDING")throw new IOException("UNEXPECTED_RECOVERY_STATUS");
            result.ClosedRecoverySnapshot=dir;
            Console.WriteLine("RECOVERY_SNAPSHOT_SAVED "+dir+" "+status);
        }
    }
    // Injectable clock/evidence decision used by the actual owned-job branch and controls.
    public static string GuardDecision(long now,long lastProgress,int interval,long pressureSince,bool harmful,bool cancelled,bool failure) {
        if(cancelled)return "EXPLICIT_OWNED_CANCELLATION";
        if(failure)return "TERMINAL_ERROR";
        if(harmful&&pressureSince>=0&&now-pressureSince>10000)return "HOST_PRESSURE_UNPUBLISHED_STOP";
        return now-lastProgress>interval?"SILENCE_INCONCLUSIVE":"OBSERVED";
    }
    public static Measurement Run(string executable,string[] arguments,string cwd,string log,ulong jobBytes,int stallMs,string attempt,string workFile) {
        IntPtr job=IntPtr.Zero,file=IntPtr.Zero;ProcessInfo process=new ProcessInfo();bool assigned=false;DiagnosticDrain drain=null;
        var initial=MemoryNow();
        var result=new Measurement{AggregateCap=jobBytes+" bytes of Windows job committed memory",InitialAvailablePhysicalBytes=initial.AvailablePhysical,InitialCommitHeadroomBytes=initial.AvailablePage,MinimumAvailablePhysicalBytes=initial.AvailablePhysical,MinimumCommitHeadroomBytes=initial.AvailablePage};var clock=Stopwatch.StartNew();
        long lastProgress=0,pressureSince=-1,lastSample=0,lastObserve=-1000,lastFlush=-30000,lastActivity=0,lastCpu=0;ulong lastIo=0;string flushedPhase="";var observer=new WorkObserver(attempt);
        try {
            job=CreateJobObject(IntPtr.Zero,null);Check(job!=IntPtr.Zero);
            var limits=new Limits();limits.BasicLimitInformation.LimitFlags=0x2000|0x200;limits.JobMemoryLimit=(UIntPtr)jobBytes;
            Check(SetInformationJobObject(job,9,ref limits,(uint)Marshal.SizeOf<Limits>()));
            var security=new Security{length=(uint)Marshal.SizeOf<Security>(),inherit=true};
            IntPtr readPipe;Check(CreatePipe(out readPipe,out file,ref security,8192));Check(SetHandleInformation(readPipe,1,0));drain=new DiagnosticDrain(readPipe,log);
            var startup=new Startup{cb=(uint)Marshal.SizeOf<Startup>(),dwFlags=0x100,hStdOutput=file,hStdError=file};
            var command=new StringBuilder(Quote(executable));foreach(var arg in arguments)command.Append(' ').Append(Quote(arg));
            // Suspended creation closes the pre-assignment resource-control gap.
            Check(CreateProcess(executable,command,IntPtr.Zero,IntPtr.Zero,true,0x4|0x08000000|0x4000,IntPtr.Zero,cwd,ref startup,out process));
            Check(AssignProcessToJobObject(job,process.process));assigned=true;Check(ResumeThread(process.thread)!=0xffffffff);CloseHandle(file);file=IntPtr.Zero;
            while(WaitForSingleObject(process.process,200)==258) {
                long now=clock.ElapsedMilliseconds;
                if(drain.Failure!=null){result.Cause="DIAGNOSTIC_TRANSPORT_FAILED";TerminateJobObject(job,124);break;}
                if(now-lastObserve>=1000){lastObserve=now;
                    ObserveRecovery(workFile,result);
                    if(observer.Read(workFile)){lastProgress=now;result.ProgressExtensions++;}
                    result.LastWorkRecord=observer.LastRecord;result.ProgressBytesRead=observer.BytesRead;result.LastWorkDelta=observer.LastDelta;
                    result.ProgressEvidence=observer.Seen?"COMPLETED_WORK_INSTRUMENTED":"MISSING_INSTRUMENTATION";
                }
                result.NoProgressMs=now-lastProgress;
                bool cancelled=File.Exists(workFile+".cancel")&&File.ReadAllText(workFile+".cancel").Trim()==attempt;
                string guard=GuardDecision(now,lastProgress,stallMs,-1,false,cancelled,false);
                if(guard=="EXPLICIT_OWNED_CANCELLATION"){result.Cause=guard;Flush(log,result,job,observer,now);TerminateJobObject(job,126);break;}
                if(guard=="SILENCE_INCONCLUSIVE")result.ProgressEvidence=guard;
                bool sampleDue=now-lastSample>=1000;if(sampleDue){lastSample=now;var memory=MemoryNow();result.CurrentAvailablePhysicalBytes=memory.AvailablePhysical;result.CurrentCommitHeadroomBytes=memory.AvailablePage;result.MinimumAvailablePhysicalBytes=Math.Min(result.MinimumAvailablePhysicalBytes,memory.AvailablePhysical);result.MinimumCommitHeadroomBytes=Math.Min(result.MinimumCommitHeadroomBytes,memory.AvailablePage);
                    if(memory.AvailablePhysical<(256UL<<20)||memory.AvailablePage<(384UL<<20)){if(pressureSince<0)pressureSince=now;if(GuardDecision(now,lastProgress,stallMs,pressureSince,true,false,false)=="HOST_PRESSURE_UNPUBLISHED_STOP"){result.Cause="HOST_PRESSURE_UNPUBLISHED_STOP";Flush(log,result,job,observer,now);Sample(executable,process.processId,log,result);TerminateJobObject(job,125);break;}}else pressureSince=-1;
                }
                if(!sampleDue)continue;
                IntPtr activity=Marshal.AllocHGlobal(Marshal.SizeOf<Accounting>());
                try {Check(QueryInformationJobObject(job,8,activity,(uint)Marshal.SizeOf<Accounting>(),IntPtr.Zero));var a=Marshal.PtrToStructure<Accounting>(activity);long cpu=a.TotalUserTime+a.TotalKernelTime;ulong activityIo=a.Io.ReadTransferCount+a.Io.WriteTransferCount;if(cpu!=lastCpu||activityIo!=lastIo)lastActivity=now;lastCpu=cpu;lastIo=activityIo;result.JobReadTransferBytes=a.Io.ReadTransferCount;result.JobWriteTransferBytes=a.Io.WriteTransferCount;}finally{Marshal.FreeHGlobal(activity);}
                IntPtr members=Marshal.AllocHGlobal(1024);
                try {
                    if(QueryInformationJobObject(job,3,members,1024,IntPtr.Zero)) {
                        int count=Marshal.ReadInt32(members,4);long rss=0;
                        for(int i=0;i<count&&i<64;i++)try {
                            int pid=(int)Marshal.ReadIntPtr(members,8+i*IntPtr.Size).ToInt64();using(var p=Process.GetProcessById(pid)) {p.Refresh();rss+=p.WorkingSet64;long peak=p.PeakWorkingSet64;string key=pid.ToString();if(!result.ProcessPeakRssBytes.ContainsKey(key)||result.ProcessPeakRssBytes[key]<peak)result.ProcessPeakRssBytes[key]=peak;}
                        } catch(ArgumentException) {} catch(InvalidOperationException) {}
                        result.SampledAggregatePeakRssBytes=Math.Max(result.SampledAggregatePeakRssBytes,rss);
                    }
                } finally {Marshal.FreeHGlobal(members);}
                string phase=observer.LastRecord.Split('\t').Length>3?observer.LastRecord.Split('\t')[3]:"";
                if(now-lastFlush>=30000||phase!=flushedPhase&&now-lastFlush>=1000){Flush(log,result,job,observer,now);lastFlush=now;flushedPhase=phase;}
            }
            WaitForSingleObject(process.process,5000);GetExitCodeProcess(process.process,out result.ExitCode);
            TerminateJobObject(job,result.ExitCode);drain.Finish();result.DiagnosticBytes=drain.Bytes;result.DiagnosticRotations=drain.Rotations;
            ObserveRecovery(workFile,result);
            IntPtr info=Marshal.AllocHGlobal(Marshal.SizeOf<Limits>());
            try {Check(QueryInformationJobObject(job,9,info,(uint)Marshal.SizeOf<Limits>(),IntPtr.Zero));var finalLimits=Marshal.PtrToStructure<Limits>(info);result.PeakJobCommittedBytes=finalLimits.PeakJobMemoryUsed.ToUInt64();result.JobReadTransferBytes=finalLimits.IoInfo.ReadTransferCount;result.JobWriteTransferBytes=finalLimits.IoInfo.WriteTransferCount;} finally {Marshal.FreeHGlobal(info);}
            IntPtr io=Marshal.AllocHGlobal(Marshal.SizeOf<Accounting>());try{Check(QueryInformationJobObject(job,8,io,(uint)Marshal.SizeOf<Accounting>(),IntPtr.Zero));var accounting=Marshal.PtrToStructure<Accounting>(io);result.JobReadTransferBytes=accounting.Io.ReadTransferCount;result.JobWriteTransferBytes=accounting.Io.WriteTransferCount;}finally{Marshal.FreeHGlobal(io);}
            if(observer.Read(workFile)){lastProgress=clock.ElapsedMilliseconds;result.ProgressExtensions++;}result.LastWorkDelta=observer.LastDelta;result.LastWorkRecord=observer.LastRecord;result.ProgressBytesRead=observer.BytesRead;result.NoProgressMs=clock.ElapsedMilliseconds-lastProgress;result.TerminalAt=DateTime.UtcNow.ToString("o");result.ElapsedMs=clock.ElapsedMilliseconds;if(result.ExitCode!=0)result.Status="FAILED_RUN_MEASURED";return result;
        } finally {
            if(!assigned&&process.process!=IntPtr.Zero)TerminateProcess(process.process,125);
            if(job!=IntPtr.Zero)CloseHandle(job);if(process.thread!=IntPtr.Zero)CloseHandle(process.thread);if(process.process!=IntPtr.Zero)CloseHandle(process.process);if(file!=IntPtr.Zero&&file!=new IntPtr(-1))CloseHandle(file);if(drain!=null)drain.Finish();
        }
    }
}
'@
if($LoadLauncherOnly){return}
$attemptIdentity=[guid]::NewGuid().ToString('N')
$workFile=$outputPath+'.work.tsv'
$javaPath = (Get-Command java).Source
$classpathFile = Join-Path $projectPath 'target/runtime-classpath.txt'
if (!(Test-Path -LiteralPath $classpathFile)) { throw 'Runtime classpath missing. Run the Maven compile dependency:build-classpath command shown by -Help.' }
$classpath = (Get-Content -Raw -LiteralPath $classpathFile).Trim()
$classDir = Join-Path $projectPath 'target/classes'
if (!(Test-Path -LiteralPath (Join-Path $classDir 'org/jsparser/Main.class'))) { throw 'Compiled host missing. Run the Maven build shown by -Help.' }
foreach ($entry in ($classpath -split ';')) { if (!(Test-Path -LiteralPath $entry -PathType Leaf)) { throw "Runtime dependency missing: $entry. Regenerate target/runtime-classpath.txt with Maven." } }
if (!$Prepare -and (!$Package -or $PackageAction -in @('produce','checkpoint','resume','recover'))) {
    if (!$NodeExecutable) {
        $NodeExecutable = Join-Path $projectPath '.runtime/node-v24.21.0-win-x64/node.exe'
        if (!(Test-Path -LiteralPath $NodeExecutable)) { $NodeExecutable = (Get-Command node -ErrorAction Stop).Source }
    }
    $NodeExecutable = (Resolve-Path -LiteralPath $NodeExecutable).Path
    $nodeVersion = & $NodeExecutable --version
    if ($LASTEXITCODE -ne 0 -or $nodeVersion -ne 'v24.21.0') { throw "Node 24.21.0 is required by the worker; selected runtime reports $nodeVersion. Use -NodeExecutable with the pinned runtime." }
    if (!(Test-Path -LiteralPath (Join-Path $projectPath 'worker/node_modules/@babel/parser/package.json'))) { throw 'Worker dependencies missing. Run npm ci in the worker directory with Node 24.21.0.' }
}
$vmArgs = @('-Djsparser.heap_health=true',('-Djsparser.gc_log=gc-'+$attemptIdentity+'.log'),('-Xlog:gc=info:file=gc-'+$attemptIdentity+'.log:time,uptime:filecount=1,filesize=2M'),('-Djsparser.attempt='+$attemptIdentity),('-Djsparser.progress.file='+$workFile),('-Xmx'+$JavaHeapMiB+'m'),'-XX:ActiveProcessorCount=2','-Djsparser.progress=true',('-Djsparser.resources.node_old_space_mib='+$NodeHeapMiB),('-Djsparser.resources.owned_job_bytes='+([long]$JobMiB*1MB)),('-Djsparser.resources.launcher_ms='+$ProgressDiagnosticMs))
if ($NodeExecutable) { $vmArgs += '-Djsparser.node='+$NodeExecutable }
if($ScratchDirectory){$scratchPath=(Resolve-Path -LiteralPath $ScratchDirectory).Path;$vmArgs+=('-Djava.io.tmpdir='+$scratchPath)}
if($ResourceProfile) { $profile=Get-Content -Raw -LiteralPath $ResourceProfile | ConvertFrom-Json -AsHashtable; foreach($key in $profile.Keys){if($key -notmatch '^[a-z_]+$' -or $profile[$key] -notmatch '^[0-9]+$'){throw 'Invalid resource profile'};$vmArgs+=('-Djsparser.resources.'+$key+'='+$profile[$key])} }
$launchArgs = $vmArgs + @('-cp',($classDir + ';' + $classpath),'org.jsparser.Main',$projectPath,$InputManifest,$outputPath)
if ($Coupling) { $launchArgs += '--coupling' }
if ($Package) { $launchArgs = $vmArgs + @('-cp',($classDir + ';' + $classpath),'org.jsparser.PackageCli',$PackageAction,$projectPath,$InputManifest,$outputPath,$RetryCause) }
if ($Prepare) { $launchArgs = $vmArgs + @('-cp',($classDir + ';' + $classpath),'org.jsparser.ProjectPrepare',$InputManifest,$SourceRoot,$outputPath) }
if ($Package -and $PackageAction -eq 'recover') {if(-not $RecoveryDirectory){throw 'RecoveryDirectory required'};$launchArgs += (Resolve-Path -LiteralPath $RecoveryDirectory).Path}
[IO.Directory]::CreateDirectory((Join-Path $projectPath 'jobs')) | Out-Null
$launchGuard = [IO.File]::Open((Join-Path $projectPath 'jobs/analysis.lock'),[IO.FileMode]::OpenOrCreate,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
try { $logSuffix = if ($PackageAction -in @('resume','validate','verify-package','estimate','recover')) { '.' + $PackageAction + '-' + [guid]::NewGuid().ToString('N') } else { '' }
    [ordered]@{Executable=$javaPath;Arguments=$launchArgs;WorkingDirectory=$workingPath;AttemptIdentity=$attemptIdentity;WorkFile=$workFile} | ConvertTo-Json -Depth 5 | Set-Content -Encoding utf8NoBOM -LiteralPath ($outputPath + $logSuffix + '.command.json')
    $measurements = [R3BoundedLauncher]::Run($javaPath,$launchArgs,$workingPath,($outputPath + $logSuffix + '.log'),([ulong]$JobMiB*1MB),$ProgressDiagnosticMs,$attemptIdentity,$workFile) }
finally { $launchGuard.Dispose() }
[ordered]@{AttemptIdentity=$attemptIdentity;WorkFile=$workFile;JavaHeapMiB=$JavaHeapMiB;NodeHeapMiB=$NodeHeapMiB;JobMiB=$JobMiB;ProgressDiagnosticMs=$ProgressDiagnosticMs;SilencePolicy='DIAGNOSTIC_ONLY_NO_TOTAL_DEADLINE';ResourceProfile=$profile;FreeWorkVolumeBytes=([IO.DriveInfo]::new([IO.Path]::GetPathRoot($outputPath))).AvailableFreeSpace;Priority='BelowNormal';ActiveProcessors=2} | ConvertTo-Json -Depth 5 | Set-Content -Encoding utf8NoBOM -LiteralPath ($outputPath + $logSuffix + '.profile.json')
$measurements | ConvertTo-Json -Depth 5 | Set-Content -Encoding utf8NoBOM -LiteralPath ($outputPath + $logSuffix + '.resources.json')
Get-Content -LiteralPath ($outputPath + $logSuffix + '.log')
if ($measurements.ExitCode -ne 0) { throw "Bounded parser exited $($measurements.ExitCode)" }

