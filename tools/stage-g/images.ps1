param([string]$Directory)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
foreach ($name in 'statement','old-balance','bill') {
    $lines = Get-Content -Encoding utf8 -LiteralPath (Join-Path $Directory "$name.txt")
    $canvas = New-Object System.Drawing.Bitmap 960, (130 + 45 * $lines.Count)
    $graphics = [System.Drawing.Graphics]::FromImage($canvas)
    $graphics.Clear([System.Drawing.Color]::WhiteSmoke)
    $font = New-Object System.Drawing.Font 'Segoe UI', 21
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $graphics.DrawString($lines[$i], $font, [System.Drawing.Brushes]::MidnightBlue, 45, (65 + 45 * $i))
    }
    $canvas.Save((Join-Path $Directory "$name.png"), [System.Drawing.Imaging.ImageFormat]::Png)
    $font.Dispose()
    $graphics.Dispose()
    $canvas.Dispose()
}
