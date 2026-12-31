# Draws assets/icon.png. Needs PowerShell 7 on Windows: pwsh tools/icon.ps1
Add-Type -AssemblyName System.Drawing
$n = 1024
function New-Round([float]$x, [float]$y, [float]$w, [float]$h, [float]$r) {
    $p = [Drawing.Drawing2D.GraphicsPath]::new()
    $d = 2 * $r
    $p.AddArc($x, $y, $d, $d, 180, 90)
    $p.AddArc($x + $w - $d, $y, $d, $d, 270, 90)
    $p.AddArc($x + $w - $d, $y + $h - $d, $d, $d, 0, 90)
    $p.AddArc($x, $y + $h - $d, $d, $d, 90, 90)
    $p.CloseFigure()
    return , $p
}
function New-Brush([string]$html) { [Drawing.SolidBrush]::new([Drawing.ColorTranslator]::FromHtml($html)) }
$big = [Drawing.Bitmap]::new($n, $n)
$g = [Drawing.Graphics]::FromImage($big)
$g.SmoothingMode = 'AntiAlias'
$g.Clear([Drawing.Color]::Transparent)
# Tile
$from = [Drawing.ColorTranslator]::FromHtml('#3B3270')
$to = [Drawing.ColorTranslator]::FromHtml('#14122B')
$tile = [Drawing.Drawing2D.LinearGradientBrush]::new([Drawing.Point]::new(0, 0), [Drawing.Point]::new($n, $n), $from, $to)
$g.FillPath($tile, (New-Round 16 16 992 992 220))
# Wall panel with a picture in it
$g.FillPath((New-Brush '#F4F1FF'), (New-Round 136 236 752 552 84))
$screen = [Drawing.Drawing2D.LinearGradientBrush]::new([Drawing.Point]::new(180, 280), [Drawing.Point]::new(844, 744),
    [Drawing.ColorTranslator]::FromHtml('#FF8A5C'), [Drawing.ColorTranslator]::FromHtml('#D93B7A'))
$g.FillPath($screen, (New-Round 180 280 664 464 46))
# Play, with round corners from a thick outline
$points = [Drawing.PointF[]]@([Drawing.PointF]::new(446, 402), [Drawing.PointF]::new(446, 622), [Drawing.PointF]::new(630, 512))
$white = New-Brush '#FFFFFF'
$pen = [Drawing.Pen]::new($white, 56)
$pen.LineJoin = 'Round'
$g.FillPolygon($white, $points)
$g.DrawPolygon($pen, $points)
$g.Dispose()
$small = [Drawing.Bitmap]::new(256, 256)
$g = [Drawing.Graphics]::FromImage($small)
$g.InterpolationMode = 'HighQualityBicubic'
$g.PixelOffsetMode = 'HighQuality'
$g.DrawImage($big, 0, 0, 256, 256)
$g.Dispose()
$small.Save((Join-Path $PSScriptRoot '../assets/icon.png'), [Drawing.Imaging.ImageFormat]::Png)
