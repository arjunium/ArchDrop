using ArchDrop.Core.Discovery;
using Xunit;

namespace ArchDrop.Core.Tests;

public class SettingsTests
{
    [Fact]
    public void SavedSettingsRoundTripWithoutPlaintextPin()
    {
        var folder = Path.Combine(Path.GetTempPath(), $"ArchDrop-settings-{Guid.NewGuid()}");
        var path = Path.Combine(folder, "settings.json");
        try
        {
            var defaults = AppSettings.Load(path, folder);
            Assert.Equal("archdrop", defaults.Alias);
            Assert.Equal(53317, defaults.Port);
            defaults.Save(path);
            var settings = new AppSettings(folder, "Office PC", 54000, "Dark", AppSettings.HashPin("084321"));
            settings.Save(path);
            Assert.Equal(settings, AppSettings.Load(path, "unused"));
            Assert.DoesNotContain("\"084321\"", File.ReadAllText(path));
            Assert.True(AppSettings.MatchesPin("084321", settings.PinHash!));
            Assert.False(AppSettings.MatchesPin("084322", settings.PinHash!));
            var device = Device.Desktop(new string('A', 64), settings);
            Assert.Equal(settings.Alias, device.Alias);
            Assert.Equal(settings.Port, device.Port);
        }
        finally
        {
            if (Directory.Exists(folder)) Directory.Delete(folder, true);
        }
    }

    [Fact]
    public void InvalidSettingsAreRejected()
    {
        var settings = new AppSettings(Path.GetTempPath());
        foreach (var bad in new[] { settings with { Alias = " " }, settings with { Alias = "a\nb" },
            settings with { Port = 0 }, settings with { Port = 65536 }, settings with { Folder = "../files" },
            settings with { Theme = "Unknown" }, settings with { PinHash = "123456" } })
            Assert.Throws<InvalidDataException>(bad.Validate);
        Assert.Throws<InvalidDataException>(() => AppSettings.HashPin("12345"));
        Assert.Throws<InvalidDataException>(() => AppSettings.HashPin("12abcd"));
    }
}
