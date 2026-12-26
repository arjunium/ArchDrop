using System.Reflection;
using Xunit;

namespace ArchDrop.Core.Tests;

public class ArchitectureTests
{
    [Fact]
    public void CoreDoesNotReferenceTheAppOrWinUI()
    {
        var references = Assembly.Load("ArchDrop.Core").GetReferencedAssemblies();
        Assert.DoesNotContain(references, reference =>
            reference.Name is "ArchDrop.App" or "Microsoft.WinUI" or "Microsoft.UI.Xaml");
    }
}
