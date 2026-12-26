using System.Globalization;
using System.Security.Cryptography;
using System.Text.Json.Serialization;

namespace ArchDrop.Core.Transfers;

public sealed record IncomingFile(string Id, string FileName, [property: JsonRequired] long Size,
    string? Sha256 = null, string? FileType = null, string? Preview = null)
{
    internal bool IsValid(string key) =>
        !string.IsNullOrWhiteSpace(key) && key == Id && Size >= 0 &&
        (Sha256 == null || (Sha256.Length == 64 && Sha256.All(char.IsAsciiHexDigit))) &&
        IsSafeName(FileName);

    private static bool IsSafeName(string name)
    {
        if (string.IsNullOrWhiteSpace(name) || name.Length > 255 ||
            name.EndsWith('.') || name.EndsWith(' ') || name.IndexOfAny(Path.GetInvalidFileNameChars()) >= 0 ||
            name.Any(c => char.IsControl(c) || char.GetUnicodeCategory(c) == UnicodeCategory.Format) ||
            name.IndexOfAny(['/', '\\', ':']) >= 0) return false;

        var stem = name.Split('.')[0].TrimEnd().ToUpperInvariant();
        if (stem is "CON" or "CONIN$" or "CONOUT$" or "NUL" or "AUX" or "PRN") return false;
        return !(stem.Length == 4 && (stem.StartsWith("COM") || stem.StartsWith("LPT"))
            && "0123456789¹²³".Contains(stem[3]));
    }

    internal async Task<bool> CopyAsync(Stream source, Stream target, Action<int> progress,
        CancellationToken token)
    {
        using var hash = Sha256 == null ? null : IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        var buffer = new byte[64 * 1024];
        long remaining = Size;
        while (remaining > 0)
        {
            var read = await source.ReadAsync(buffer.AsMemory(0, (int)Math.Min(remaining, buffer.Length)), token);
            if (read == 0) throw new InvalidDataException("Incomplete upload.");
            hash?.AppendData(buffer, 0, read);
            await target.WriteAsync(buffer.AsMemory(0, read), token);
            remaining -= read;
            progress(read);
        }
        if (await source.ReadAsync(buffer.AsMemory(0, 1), token) != 0)
            throw new InvalidDataException("Upload exceeds declared size.");
        return hash == null || hash.GetHashAndReset().AsSpan().SequenceEqual(Convert.FromHexString(Sha256!));
    }

    internal string Publish(string temp, string folder)
    {
        var extension = Path.GetExtension(FileName);
        var stem = Path.GetFileNameWithoutExtension(FileName);
        for (var n = 0; ; n++)
        {
            var name = FileName;
            if (n > 0)
            {
                var suffix = $" ({n})";
                var length = Math.Min(stem.Length, 255 - extension.Length - suffix.Length);
                if (length <= 0) throw new IOException("File name too long.");
                if (char.IsHighSurrogate(stem[length - 1])) length--;
                name = stem[..length] + suffix + extension;
            }
            var path = Path.Combine(folder, name);
            try
            {
                File.Move(temp, path, overwrite: false);
                return name;
            }
            catch (IOException) when (n < 10000 && (File.Exists(path) || Directory.Exists(path))) { }
        }
    }
}
