# Render the native title-bar mark into a multi-resolution Windows icon.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName PresentationCore, WindowsBase
$app = Join-Path $PSScriptRoot '..\src\ArchDrop.App'
[xml]$xaml = Get-Content (Join-Path $app 'MainWindow.xaml') -Raw -Encoding UTF8
$paths = $xaml.SelectNodes("//*[local-name()='Grid' and @*[local-name()='Name']='TitleRegion']/*[local-name()='Canvas']/*[local-name()='Path']")
if ($paths.Count -ne 3) { throw 'Expected the three ArchDrop logo paths in TitleRegion.' }

$visual = [Windows.Media.DrawingVisual]::new()
$ctx = $visual.RenderOpen()
$tile = [Windows.Media.LinearGradientBrush]::new(
    [Windows.Media.ColorConverter]::ConvertFromString('#373052'),
    [Windows.Media.ColorConverter]::ConvertFromString('#121021'), 65)
$ctx.DrawRoundedRectangle($tile, $null, [Windows.Rect]::new(1,1,62,62), 15, 15)
$ctx.PushTransform([Windows.Media.TranslateTransform]::new(8,7))
$ctx.PushTransform([Windows.Media.ScaleTransform]::new(1.6,1.6))
foreach ($path in $paths) {
    $brush = [Windows.Media.SolidColorBrush]::new([Windows.Media.ColorConverter]::ConvertFromString($path.Fill))
    $ctx.DrawGeometry($brush, $null, [Windows.Media.Geometry]::Parse($path.Data))
}
$ctx.Pop()
$ctx.Pop()
$ctx.Close()

$sizes = 16,20,24,32,40,48,64,96,128,256
$images = [Collections.Generic.List[byte[]]]::new()
foreach ($size in $sizes) {
    $dpi = 96 * $size / 64
    $bitmap = [Windows.Media.Imaging.RenderTargetBitmap]::new($size,$size,$dpi,$dpi,[Windows.Media.PixelFormats]::Pbgra32)
    $bitmap.Render($visual)
    $png = [Windows.Media.Imaging.PngBitmapEncoder]::new()
    $png.Frames.Add([Windows.Media.Imaging.BitmapFrame]::Create($bitmap))
    $buffer = [IO.MemoryStream]::new()
    $png.Save($buffer)
    $images.Add($buffer.ToArray())
    $buffer.Dispose()
}
$assets = [IO.Directory]::CreateDirectory((Join-Path $app 'Assets'))
$out = [IO.BinaryWriter]::new([IO.File]::Create((Join-Path $assets.FullName 'ArchDrop.ico')))
try {
    $out.Write([uint16]0)
    $out.Write([uint16]1)
    $out.Write([uint16]$sizes.Count)
    $offset = 6 + 16 * $sizes.Count
    for ($i=0; $i -lt $sizes.Count; $i++) {
        $side = [byte]($sizes[$i] % 256)
        $out.Write([byte[]]@($side,$side,0,0))
        $out.Write([uint16]1)
        $out.Write([uint16]32)
        $out.Write([uint32]$images[$i].Length)
        $out.Write([uint32]$offset)
        $offset += $images[$i].Length
    }
    foreach ($image in $images) { $out.Write($image) }
} finally { $out.Dispose() }
