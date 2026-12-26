# Generate every Windows and Android icon asset from the single source PNG.
# The white artwork is placed inside the safe area so launcher masks never crop it.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$root = Split-Path $PSScriptRoot
$source = Join-Path $root 'docs\archdrop-icon.png'
if (!(Test-Path $source)) { throw "Missing source icon: $source" }

# Android adaptive icons use a 108dp canvas with a 66dp-diameter safe circle.
# Windows tiles and legacy icons get slightly larger artwork, still clear of rounded masks.
$safeScale = 0.555
$tileScale = 0.70
$purple = [Drawing.Color]::FromArgb(139, 92, 246)

function Extract-Mark([Drawing.Bitmap]$src) {
    $rect = [Drawing.Rectangle]::new(0, 0, $src.Width, $src.Height)
    $data = $src.LockBits($rect, [Drawing.Imaging.ImageLockMode]::ReadOnly,
        [Drawing.Imaging.PixelFormat]::Format32bppArgb)
    try {
        $bytes = [byte[]]::new($data.Stride * $data.Height)
        [Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $bytes.Length)
        $mark = [Drawing.Bitmap]::new($src.Width, $src.Height, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
        $out = $mark.LockBits($rect, [Drawing.Imaging.ImageLockMode]::WriteOnly,
            [Drawing.Imaging.PixelFormat]::Format32bppArgb)
        try {
            $dst = [byte[]]::new($out.Stride * $out.Height)
            $minX = $src.Width; $minY = $src.Height; $maxX = -1; $maxY = -1
            for ($y = 0; $y -lt $src.Height; $y++) {
                for ($x = 0; $x -lt $src.Width; $x++) {
                    $i = $y * $data.Stride + $x * 4
                    $b = $bytes[$i]; $g = $bytes[$i + 1]; $r = $bytes[$i + 2]
                    # Least-squares coverage over the flat purple background; channels near 255 carry little signal.
                    $a = (($r - 139) * 116.0 + ($g - 92) * 163.0 + ($b - 246) * 9.0) / (116.0 * 116.0 + 163.0 * 163.0 + 9.0 * 9.0)
                    if ($a -lt 0.02) { $a = 0.0 } elseif ($a -gt 0.98) { $a = 1.0 }
                    if ($a -gt 0) {
                        if ($x -lt $minX) { $minX = $x }
                        if ($x -gt $maxX) { $maxX = $x }
                        if ($y -lt $minY) { $minY = $y }
                        if ($y -gt $maxY) { $maxY = $y }
                    }
                    $j = $y * $out.Stride + $x * 4
                    $dst[$j] = 255; $dst[$j + 1] = 255; $dst[$j + 2] = 255
                    $dst[$j + 3] = [byte][Math]::Round($a * 255)
                }
            }
            [Runtime.InteropServices.Marshal]::Copy($dst, 0, $out.Scan0, $dst.Length)
        } finally { $mark.UnlockBits($out) }
    } finally { $src.UnlockBits($data) }
    return [PSCustomObject]@{ Mark = $mark; Box = [Drawing.Rectangle]::FromLTRB($minX, $minY, $maxX + 1, $maxY + 1) }
}

function New-Canvas([int]$size, [Drawing.Color]$background, [string]$shape = 'square') {
    $bmp = [Drawing.Bitmap]::new($size, $size, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = [Drawing.Drawing2D.SmoothingMode]::HighQuality
    $g.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $g.CompositingQuality = [Drawing.Drawing2D.CompositingQuality]::HighQuality
    if ($background.A -gt 0) {
        $brush = [Drawing.SolidBrush]::new($background)
        $path = [Drawing.Drawing2D.GraphicsPath]::new()
        switch ($shape) {
            'rounded' {
                $r = [int][Math]::Round($size * 0.22)
                $path.AddArc(0, 0, 2 * $r, 2 * $r, 180, 90)
                $path.AddArc($size - 2 * $r, 0, 2 * $r, 2 * $r, 270, 90)
                $path.AddArc($size - 2 * $r, $size - 2 * $r, 2 * $r, 2 * $r, 0, 90)
                $path.AddArc(0, $size - 2 * $r, 2 * $r, 2 * $r, 90, 90)
                $path.CloseFigure()
            }
            default { $g.FillRectangle($brush, 0, 0, $size, $size) }
        }
        if ($shape -ne 'square') { $g.FillPath($brush, $path) }
        $path.Dispose()
        $brush.Dispose()
    }
    return [PSCustomObject]@{ Bitmap = $bmp; Graphics = $g }
}

function Draw-Mark([Drawing.Graphics]$g, [Drawing.Bitmap]$mark, [Drawing.Rectangle]$box,
                   [int]$size, [double]$scale, [Drawing.Color]$color) {
    $sourceSize = [double]$mark.Width
    $ratio = $scale * $size / $sourceSize
    $w = [int][Math]::Round($box.Width * $ratio)
    $h = [int][Math]::Round($box.Height * $ratio)
    $x = [int][Math]::Round(($size - $w) / 2.0)
    $y = [int][Math]::Round(($size - $h) / 2.0)
    $target = [Drawing.Bitmap]::new($w, $h, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $tg = [Drawing.Graphics]::FromImage($target)
    $tg.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $tg.PixelOffsetMode = [Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $tg.DrawImage($mark, [Drawing.Rectangle]::new(0, 0, $w, $h), $box, [Drawing.GraphicsUnit]::Pixel)
    $tg.Dispose()
    if ($color.ToArgb() -ne [Drawing.Color]::White.ToArgb()) {
        # Recolor alpha for the Android monochrome (themed icon) layer.
        $data = $target.LockBits([Drawing.Rectangle]::new(0, 0, $w, $h),
            [Drawing.Imaging.ImageLockMode]::ReadWrite, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
        $bytes = [byte[]]::new($data.Stride * $h)
        [Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $bytes.Length)
        for ($i = 0; $i -lt $bytes.Length; $i += 4) {
            $bytes[$i] = $color.B; $bytes[$i + 1] = $color.G; $bytes[$i + 2] = $color.R
        }
        [Runtime.InteropServices.Marshal]::Copy($bytes, 0, $data.Scan0, $bytes.Length)
        $target.UnlockBits($data)
    }
    $g.DrawImage($target, $x, $y, $w, $h)
    $target.Dispose()
}

function Save-Png([Drawing.Bitmap]$bmp, [string]$path) {
    $dir = Split-Path $path
    [IO.Directory]::CreateDirectory($dir) | Out-Null
    $bmp.Save($path, [Drawing.Imaging.ImageFormat]::Png)
}

$src = [Drawing.Bitmap]::new($source)
$extracted = Extract-Mark $src
$mark = $extracted.Mark
$box = $extracted.Box
$pad = 8
$box = [Drawing.Rectangle]::new(
    [Math]::Max(0, $box.X - $pad), [Math]::Max(0, $box.Y - $pad),
    [Math]::Min($mark.Width, $box.Right + $pad) - [Math]::Max(0, $box.X - $pad),
    [Math]::Min($mark.Height, $box.Bottom + $pad) - [Math]::Max(0, $box.Y - $pad))
Write-Host "Artwork bounds in source: $box"

# --- Windows multi-resolution ICO ---
$app = Join-Path $root 'src\ArchDrop.App\Assets'
$sizes = 16, 20, 24, 32, 40, 48, 64, 96, 128, 256
$pngs = [Collections.Generic.List[byte[]]]::new()
foreach ($size in $sizes) {
    $c = New-Canvas $size $purple
    Draw-Mark $c.Graphics $mark $box $size $tileScale ([Drawing.Color]::White)
    $stream = [IO.MemoryStream]::new()
    $c.Bitmap.Save($stream, [Drawing.Imaging.ImageFormat]::Png)
    $pngs.Add($stream.ToArray())
    $stream.Dispose()
    $c.Graphics.Dispose(); $c.Bitmap.Dispose()
}
$ico = [IO.BinaryWriter]::new([IO.File]::Create((Join-Path $app 'ArchDrop.ico')))
try {
    $ico.Write([uint16]0); $ico.Write([uint16]1); $ico.Write([uint16]$sizes.Count)
    $offset = 6 + 16 * $sizes.Count
    for ($i = 0; $i -lt $sizes.Count; $i++) {
        $side = [byte]($sizes[$i] % 256)
        $ico.Write([byte[]]@($side, $side, 0, 0))
        $ico.Write([uint16]1); $ico.Write([uint16]32)
        $ico.Write([uint32]$pngs[$i].Length); $ico.Write([uint32]$offset)
        $offset += $pngs[$i].Length
    }
    foreach ($p in $pngs) { $ico.Write($p) }
} finally { $ico.Dispose() }

# --- Windows in-app title mark and README icon ---
$c = New-Canvas 128 $purple 'rounded'
Draw-Mark $c.Graphics $mark $box 128 $tileScale ([Drawing.Color]::White)
Save-Png $c.Bitmap (Join-Path $app 'ArchDrop.png')
$c.Graphics.Dispose(); $c.Bitmap.Dispose()
$c = New-Canvas 256 $purple
Draw-Mark $c.Graphics $mark $box 256 $tileScale ([Drawing.Color]::White)
Save-Png $c.Bitmap (Join-Path $root 'docs\archdrop.png')
$c.Graphics.Dispose(); $c.Bitmap.Dispose()

# --- Android adaptive, themed, and legacy launcher icons ---
$densities = @{ mdpi = 1; hdpi = 1.5; xhdpi = 2; xxhdpi = 3; xxxhdpi = 4 }
foreach ($entry in $densities.GetEnumerator()) {
    $d = $entry.Key; $m = [double]$entry.Value
    $dir = Join-Path $root "android\app\src\main\res\mipmap-$d"
    foreach ($name in 'ic_launcher_foreground', 'ic_launcher_monochrome') {
        $size = [int][Math]::Round(108 * $m)
        $c = New-Canvas $size ([Drawing.Color]::Transparent)
        Draw-Mark $c.Graphics $mark $box $size $safeScale ([Drawing.Color]::Black)
        if ($name -eq 'ic_launcher_foreground') {
            # Recolor to white for the normal adaptive foreground.
            $data = $c.Bitmap.LockBits([Drawing.Rectangle]::new(0, 0, $size, $size),
                [Drawing.Imaging.ImageLockMode]::ReadWrite, [Drawing.Imaging.PixelFormat]::Format32bppArgb)
            $bytes = [byte[]]::new($data.Stride * $size)
            [Runtime.InteropServices.Marshal]::Copy($data.Scan0, $bytes, 0, $bytes.Length)
            for ($i = 0; $i -lt $bytes.Length; $i += 4) {
                $bytes[$i] = 255; $bytes[$i + 1] = 255; $bytes[$i + 2] = 255
            }
            [Runtime.InteropServices.Marshal]::Copy($bytes, 0, $data.Scan0, $bytes.Length)
            $c.Bitmap.UnlockBits($data)
        }
        Save-Png $c.Bitmap (Join-Path $dir "$name.png")
        $c.Graphics.Dispose(); $c.Bitmap.Dispose()
    }
    # In-app header icon matching the launcher.
    $header = [int][Math]::Round(32 * $m)
    $c = New-Canvas $header $purple 'rounded'
    Draw-Mark $c.Graphics $mark $box $header $tileScale ([Drawing.Color]::White)
    $headerDir = Join-Path $root "android\app\src\main\res\drawable-$d"
    Save-Png $c.Bitmap (Join-Path $headerDir 'ic_archdrop_mark.png')
    $c.Graphics.Dispose(); $c.Bitmap.Dispose()
}

$mark.Dispose(); $src.Dispose()
Write-Host 'Generated Windows ICO/PNG and Android launcher assets.'
