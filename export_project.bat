@echo off
chcp 65001 >nul
echo Starting fast context dump...

powershell.exe -NoProfile -ExecutionPolicy Bypass -Command ^
  "$root = '%~dp0'.TrimEnd('\');" ^
  "$docs = [Environment]::GetFolderPath('MyDocuments');" ^
  "$outDir = Join-Path $docs 'AI_Project_Contexts';" ^
  "[System.IO.Directory]::CreateDirectory($outDir) | Out-Null;" ^
  "$stamp = Get-Date -Format 'yyyy-MM-dd_HH-mm-ss';" ^
  "$outFile = Join-Path $outDir ('ProjectDump_' + $stamp + '.txt');" ^
  "$exDirs = [System.Collections.Generic.HashSet[string]]::new([string[]]@('.git','.idea','.vs','.tools','.gradle','build','bin','obj','node_modules','packages','out','tmp','gradle','keys','TestResults'), [System.StringComparer]::OrdinalIgnoreCase);" ^
  "$inExts = [System.Collections.Generic.HashSet[string]]::new([string[]]@('.cs','.java','.kt','.xml','.gradle','.kts','.json','.csproj','.sln','.md','.html','.css','.js','.properties','.bat','.ps1'), [System.StringComparer]::OrdinalIgnoreCase);" ^
  "$q = [System.Collections.Generic.Queue[string]]::new();" ^
  "$q.Enqueue($root);" ^
  "$files = [System.Collections.Generic.List[string]]::new();" ^
  "while ($q.Count -gt 0) {" ^
  "  $curr = $q.Dequeue();" ^
  "  try {" ^
  "    foreach ($d in [System.IO.Directory]::GetDirectories($curr)) {" ^
  "      $name = [System.IO.Path]::GetFileName($d);" ^
  "      if (-not $exDirs.Contains($name) -and -not $name.StartsWith('smoke-')) { $q.Enqueue($d); }" ^
  "    }" ^
  "    foreach ($f in [System.IO.Directory]::GetFiles($curr)) {" ^
  "      $ext = [System.IO.Path]::GetExtension($f);" ^
  "      if ($inExts.Contains($ext) -and [System.IO.Path]::GetFileName($f) -ne 'dump.bat') { $files.Add($f); }" ^
  "    }" ^
  "  } catch {}" ^
  "}" ^
  "$sb = [System.Text.StringBuilder]::new();" ^
  "[void]$sb.AppendLine('=========================================');" ^
  "[void]$sb.AppendLine('              PROJECT TREE               ');" ^
  "[void]$sb.AppendLine('=========================================');" ^
  "foreach ($f in $files) {" ^
  "  $rel = $f.Substring($root.Length).TrimStart('\');" ^
  "  [void]$sb.AppendLine($rel);" ^
  "}" ^
  "[void]$sb.AppendLine(\"`r`n=========================================\");" ^
  "[void]$sb.AppendLine('              FILE CONTENTS              ');" ^
  "[void]$sb.AppendLine('=========================================');" ^
  "foreach ($f in $files) {" ^
  "  $rel = $f.Substring($root.Length).TrimStart('\');" ^
  "  [void]$sb.AppendLine(\"`r`n`r`n################################################################################\");" ^
  "  [void]$sb.AppendLine('### FILE: ' + $rel);" ^
  "  [void]$sb.AppendLine(\"################################################################################`r`n\");" ^
  "  try {" ^
  "    $txt = [System.IO.File]::ReadAllText($f, [System.Text.Encoding]::UTF8);" ^
  "    [void]$sb.AppendLine($txt);" ^
  "  } catch {" ^
  "    [void]$sb.AppendLine('[Error reading file]');" ^
  "  }" ^
  "}" ^
  "[System.IO.File]::WriteAllText($outFile, $sb.ToString(), [System.Text.Encoding]::UTF8);" ^
  "Write-Host ('SUCCESS! Extracted ' + $files.Count + ' files.') -ForegroundColor Green;" ^
  "Write-Host ('Saved to: ' + $outFile) -ForegroundColor Yellow;" ^
  "explorer.exe /select,$outFile;"

pause