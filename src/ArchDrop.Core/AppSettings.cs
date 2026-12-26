using System.Security.Cryptography;
using System.Text.Json;

namespace ArchDrop.Core;

public sealed record AppSettings(string Folder, string Alias = "ArchDrop", int Port = 53317,
    string Theme = "System", string? PinHash = null)
{
    public void Validate()
    {
        if (string.IsNullOrWhiteSpace(Alias) || Alias.Length > 64 || Alias.Any(char.IsControl))
            throw new InvalidDataException("Enter a device name of 1–64 characters.");
        if (Port is < 1 or > 65535) throw new InvalidDataException("Enter a port from 1 to 65535.");
        if (string.IsNullOrWhiteSpace(Folder) || !Path.IsPathFullyQualified(Folder) ||
            Folder.StartsWith(@"\\") || File.Exists(Folder))
            throw new InvalidDataException("Choose a local download folder.");
        if (Theme is not ("Light" or "Dark" or "System"))
            throw new InvalidDataException("Choose a valid theme.");
        if (PinHash != null && (PinHash.Length != 96 || !PinHash.All(char.IsAsciiHexDigit)))
            throw new InvalidDataException("The saved PIN is invalid. Set a new PIN.");
    }

    public static AppSettings Load(string path, string defaultFolder)
    {
        if (!File.Exists(path)) return new(defaultFolder);
        var settings = JsonSerializer.Deserialize<AppSettings>(File.ReadAllText(path))
            ?? throw new InvalidDataException("Empty settings file.");
        settings.Validate();
        return settings;
    }

    public void Save(string path)
    {
        Validate();
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var pending = path + ".tmp";
        File.WriteAllText(pending, JsonSerializer.Serialize(this));
        File.Move(pending, path, overwrite: true);
    }

    public static string HashPin(string pin)
    {
        if (pin.Length != 6 || !pin.All(char.IsAsciiDigit))
            throw new InvalidDataException("Enter a six-digit PIN.");
        var salt = RandomNumberGenerator.GetBytes(16);
        return Convert.ToHexString(salt) + Convert.ToHexString(Derive(pin, salt));
    }

    public static bool MatchesPin(string pin, string hash) =>
        pin.Length == 6 && pin.All(char.IsAsciiDigit) && CryptographicOperations.FixedTimeEquals(
            Derive(pin, Convert.FromHexString(hash[..32])), Convert.FromHexString(hash[32..]));

    private static byte[] Derive(string pin, byte[] salt) =>
        Rfc2898DeriveBytes.Pbkdf2(pin, salt, 600000, HashAlgorithmName.SHA256, 32);
}
