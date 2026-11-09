param([ValidateSet('check','publish','qualify')][string]$Action,[string]$Stage,[string]$Destination)
$ErrorActionPreference='Stop'
Add-Type @"
using System;using System.IO;using System.Runtime.InteropServices;using Microsoft.Win32.SafeHandles;
public static class R13Storage {
 [StructLayout(LayoutKind.Sequential)] struct Info { public uint Attr; public System.Runtime.InteropServices.ComTypes.FILETIME Created,Accessed,Written;public uint Volume,High,Low,Links,IndexHigh,IndexLow; }
 [DllImport("kernel32.dll",SetLastError=true)] static extern bool GetFileInformationByHandle(SafeFileHandle f,out Info i);
 [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool MoveFileEx(string a,string b,uint flags);
 public static void Ancestors(string p){for(string a=Path.GetFullPath(p);a!=null;a=Path.GetDirectoryName(a)){if((File.GetAttributes(a)&FileAttributes.ReparsePoint)!=0)throw new IOException("OUTPUT_REPARSE_PATH");}}
 public static void Check(string path){
  string p=Path.GetFullPath(path);Ancestors(p);
  if(Directory.Exists(p)){foreach(string child in Directory.GetFileSystemEntries(p))Check(child);}else{
   using(var f=new FileStream(p,FileMode.Open,FileAccess.Read,FileShare.Read)){Info i;if(!GetFileInformationByHandle(f.SafeFileHandle,out i))throw new System.ComponentModel.Win32Exception();if(i.Links!=1)throw new IOException("OUTPUT_HARDLINK_ALIAS");}
  }
 }
 public static void Move(string a,string b){Check(a);Ancestors(Path.GetDirectoryName(b));if(File.Exists(b)||Directory.Exists(b))throw new IOException("NO_CLOBBER");if(!MoveFileEx(a,b,8))throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());}
}
"@
if($Action -eq 'check'){[R13Storage]::Check($Stage);'{"status":"SATISFIED","policy":"WINDOWS_REGULAR_SINGLE_LINK_R13"}';exit}
if($Action -eq 'publish'){[R13Storage]::Move($Stage,$Destination);[R13Storage]::Check($Destination);'{"status":"SATISFIED","policy":"WINDOWS_MOVEFILEEX_NO_REPLACE_R13"}';exit}
$probe=Join-Path $Stage ('storage-probe-'+[guid]::NewGuid().ToString('N'))
[IO.Directory]::CreateDirectory($probe)|Out-Null
$a=Join-Path $probe 'a';$b=Join-Path $probe 'b';$c=Join-Path $probe 'c'
[IO.Directory]::CreateDirectory($a)|Out-Null;[IO.Directory]::CreateDirectory($b)|Out-Null
[IO.File]::WriteAllText((Join-Path $a 'marker'),'source');[IO.File]::WriteAllText((Join-Path $b 'marker'),'destination')
$rejected=$false;try{[R13Storage]::Move($a,$b)}catch{$rejected=$true}
if(!$rejected -or [IO.File]::ReadAllText((Join-Path $b 'marker')) -ne 'destination'){throw 'NO_CLOBBER_NOT_QUALIFIED'}
[R13Storage]::Move($a,$c)
if([IO.Directory]::Exists($a) -or [IO.File]::ReadAllText((Join-Path $c 'marker')) -ne 'source'){throw 'MOVE_NOT_QUALIFIED'}
$caseRejected=$false;try{[IO.File]::Open((Join-Path $c 'MARKER'),[IO.FileMode]::CreateNew).Dispose()}catch{$caseRejected=$true}
if(!$caseRejected){throw 'CASE_POLICY_NOT_QUALIFIED'}
$link=Join-Path $probe 'junction';New-Item -ItemType Junction -Path $link -Target $c|Out-Null
$linkRejected=$false;try{[R13Storage]::Check($link)}catch{$linkRejected=$true};if(!$linkRejected){throw 'REPARSE_POLICY_NOT_QUALIFIED'}
# The probe is retained as private qualification evidence; it is never included in package membership.
'{"status":"SATISFIED","policy":"WINDOWS_LOCAL_NTFS_R13","existing_destination_preserved":true,"case_collision_rejected":true,"junction_rejected":true,"move_observed":true,"limitation":"Local filesystem and current owner; no hostile same-owner concurrent mutation guarantee"}'
