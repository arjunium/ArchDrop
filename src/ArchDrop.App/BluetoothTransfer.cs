using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;

namespace ArchDrop.App;

// Use the same Windows Bluetooth File Transfer drop target as Explorer's Send To menu.
// fsquirt.exe -send alone would ask the user to select the files a second time.
internal static class BluetoothTransfer
{
    private static readonly Guid BluetoothDropTarget = new("047EA9A0-93BB-415F-A1C3-D7AEB3DD5087");
    private static readonly Guid DataObjectHandler = new("B8C0BD9F-ED24-455C-83E6-D5390C4FE8C4");
    private const uint Copy = 1;

    public static void Open(string[] files)
    {
        if (files.Length == 0) throw new ArgumentException("Choose one or more files first.");
        var items = new IntPtr[files.Length];
        IShellItemArray? array = null;
        IDataObject? selection = null;
        IDropTarget? target = null;
        try
        {
            for (var i = 0; i < files.Length; i++)
            {
                if (!Path.IsPathFullyQualified(files[i]) || !File.Exists(files[i]))
                    throw new FileNotFoundException("A selected file is unavailable. Choose the files again.");
                Marshal.ThrowExceptionForHR(SHParseDisplayName(files[i], IntPtr.Zero, out items[i], 0, out _));
            }

            // Absolute identifiers allow a selection to span multiple directories.
            Marshal.ThrowExceptionForHR(SHCreateShellItemArrayFromIDLists((uint)items.Length, items, out array));
            var iid = typeof(IDataObject).GUID;
            array.BindToHandler(IntPtr.Zero, in DataObjectHandler, in iid, out selection);
            var type = Type.GetTypeFromCLSID(BluetoothDropTarget, throwOnError: true)!;
            target = (IDropTarget)Activator.CreateInstance(type)!;
            var effect = Copy;
            target.Drop(selection, 0, 0, ref effect);
        }
        finally
        {
            if (target != null) Marshal.ReleaseComObject(target);
            if (selection != null) Marshal.ReleaseComObject(selection);
            if (array != null) Marshal.ReleaseComObject(array);
            foreach (var item in items) Marshal.FreeCoTaskMem(item);
        }
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int SHParseDisplayName(string name, IntPtr context, out IntPtr item,
        uint attributes, out uint result);

    [DllImport("shell32.dll", ExactSpelling = true)]
    private static extern int SHCreateShellItemArrayFromIDLists(uint count, [In] IntPtr[] items,
        out IShellItemArray array);

    [ComImport, Guid("B63EA76D-1F85-456F-A19C-48159EFA858B"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IShellItemArray
    {
        void BindToHandler(IntPtr context, in Guid handler, in Guid iid, out IDataObject data);
    }

    [ComImport, Guid("00000122-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IDropTarget
    {
        void DragEnter(IDataObject data, uint keys, long point, ref uint effect);
        void DragOver(uint keys, long point, ref uint effect);
        void DragLeave();
        void Drop(IDataObject data, uint keys, long point, ref uint effect);
    }
}
