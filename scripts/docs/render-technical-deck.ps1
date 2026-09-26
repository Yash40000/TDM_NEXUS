param([string]$OutputDirectory = 'target-data-spec/docs-qa')
$ErrorActionPreference = 'Stop'
$taskRoot = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$deckPath = Join-Path $taskRoot 'docs/client/SCENARA_TECHNICAL_SPECIFICATION.pptx'
$renderPath = [System.IO.Path]::GetFullPath((Join-Path $taskRoot $OutputDirectory))
if (-not $renderPath.StartsWith($taskRoot + [System.IO.Path]::DirectorySeparatorChar)) { throw 'QA output must stay in the project.' }
New-Item -ItemType Directory -Force -Path $renderPath | Out-Null
$pptApp = New-Object -ComObject PowerPoint.Application
$presentation = $null
try {
    $presentation = $pptApp.Presentations.Open($deckPath, -1, 0, 0)
    $issues = @()
    foreach ($slide in $presentation.Slides) {
        $slide.Export((Join-Path $renderPath ('slide-{0:D2}.png' -f $slide.SlideIndex)), 'PNG', 1600, 900)
        foreach ($shape in $slide.Shapes) {
            if ($shape.HasTextFrame -eq -1 -and $shape.TextFrame.HasText -eq -1) {
                $textRange = $shape.TextFrame.TextRange
                if ($textRange.BoundHeight -gt ($shape.Height + 3) -or $textRange.BoundWidth -gt ($shape.Width + 3)) {
                    $issues += "Slide $($slide.SlideIndex): text exceeds box: $($textRange.Text.Substring(0,[Math]::Min(70,$textRange.Text.Length)))"
                }
            }
        }
    }
    Write-Output "Rendered $($presentation.Slides.Count) slides to $renderPath"
    if ($issues.Count) { $issues | Write-Output; throw 'Text bounds require review' }
    Write-Output 'PowerPoint text-box bounds: passed'
} finally {
    if ($presentation) { $presentation.Close() }
    $pptApp.Quit()
    [System.Runtime.InteropServices.Marshal]::ReleaseComObject($pptApp) | Out-Null
}
