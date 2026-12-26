using System.Text.Json.Serialization;

namespace ArchDrop.Core.Discovery;

public sealed record Device(string Alias, string Version, string Fingerprint,
    int Port, string Protocol, string? DeviceModel = null, string? DeviceType = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] bool? Announce = null)
{
    public static Device Desktop(string fingerprint, AppSettings? settings = null) =>
        new(settings?.Alias ?? "ArchDrop", "2.2", fingerprint, settings?.Port ?? 53317,
            "https", "Windows", "desktop");

    internal bool IsPeer(string localFingerprint) =>
        !string.IsNullOrWhiteSpace(Alias) && Alias.Length <= 128 && !Alias.Any(char.IsControl)
        && Version?.StartsWith("2.", StringComparison.Ordinal) == true
        && Protocol == "https" && Port is > 0 and <= 65535
        && Fingerprint is { Length: 64 } && Fingerprint.All(char.IsAsciiHexDigit)
        && !Fingerprint.Equals(localFingerprint, StringComparison.OrdinalIgnoreCase);
}
