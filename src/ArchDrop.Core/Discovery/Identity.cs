using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace ArchDrop.Core.Discovery;

public static class Identity
{
    public static X509Certificate2 Load()
    {
        using var store = new X509Store("ArchDrop", StoreLocation.CurrentUser);
        store.Open(OpenFlags.ReadWrite);
        var existing = store.Certificates.FirstOrDefault(c =>
            c.HasPrivateKey && c.Subject == "CN=ArchDrop" && c.NotAfter > DateTime.Now);
        if (existing != null) return existing;

        using var key = RSA.Create(2048);
        var request = new CertificateRequest("CN=ArchDrop", key, HashAlgorithmName.SHA256,
            RSASignaturePadding.Pkcs1);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, true));
        using var generated = request.CreateSelfSigned(DateTimeOffset.UtcNow.AddDays(-1),
            DateTimeOffset.UtcNow.AddYears(10));
        var certificate = X509CertificateLoader.LoadPkcs12(generated.Export(X509ContentType.Pfx),
            null, X509KeyStorageFlags.UserKeySet | X509KeyStorageFlags.PersistKeySet);
        store.Add(certificate);
        return certificate;
    }
}
