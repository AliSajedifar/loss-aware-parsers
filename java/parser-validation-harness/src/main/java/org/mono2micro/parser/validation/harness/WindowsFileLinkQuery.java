package org.mono2micro.parser.validation.harness;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;

/** Fresh, no-follow Windows handle observations. No file ownership answers are retained. */
final class WindowsFileLinkQuery {
    private static final int READ_ATTRIBUTES = 0x80;
    private static final int SHARE_READ_WRITE = 3; // Deliberately no FILE_SHARE_DELETE.
    private static final int OPEN_EXISTING = 3;
    private static final int OPEN_REPARSE_POINT = 0x00200000;
    private static final int DIRECTORY_OR_REPARSE = 0x10 | 0x400;

    private WindowsFileLinkQuery() { }

    static int linkCount(Path file) throws IOException {
        try {
            return linkCount(file, Backend.API);
        } catch (LinkageError | SecurityException unavailable) {
            throw new IOException("Windows exclusive-storage query is unavailable: " + file, unavailable);
        }
    }

    // Per-call injection for deterministic failure controls; production always uses Backend.API.
    static int linkCount(Path file, WinApi api) throws IOException {
        requireNotInterrupted(file);
        Path path = file.toAbsolutePath().normalize();
        BasicFileAttributes before = attributes(path);
        try (Handle first = open(path, api)) {
            Observation observed = observe(first, path, api);
            // Reopen the requested name while the original handle denies rename/delete. This
            // attributes the result to the current name even if an ancestor was changed. The
            // full 128-bit FILE_ID_INFO is used, including on ReFS (not a truncated file index).
            try (Handle second = open(path, api)) {
                Observation replay = observe(second, path, api);
                BasicFileAttributes after = attributes(path);
                // fileKey is optional on Java's Windows provider. Native FILE_ID_INFO above
                // supplies the identity proof; optional Java keys are only a stability check.
                if (!Arrays.equals(observed.identity(), replay.identity())
                        || observed.links() != replay.links()
                        || observed.size() != replay.size()
                        || observed.size() != before.size() || observed.size() != after.size()
                        || !java.util.Objects.equals(before.fileKey(), after.fileKey())
                        || !before.creationTime().equals(after.creationTime())
                        || !before.lastModifiedTime().equals(after.lastModifiedTime()))
                    throw failure(path, "file identity or metadata changed during query");
                requireNotInterrupted(path);
                return observed.links();
            }
        }
    }

    private static BasicFileAttributes attributes(Path file) throws IOException {
        BasicFileAttributes value = Files.readAttributes(file, BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (!value.isRegularFile() || value.isSymbolicLink() || value.isOther())
            throw failure(file, "non-regular or linked entry");
        return value;
    }

    private static Handle open(Path file, WinApi api) throws IOException {
        requireNotInterrupted(file);
        String name = ScientificInputIdentityVerifier.windowsExtendedPath(file);
        if (name.length() >= 32767) throw failure(file, "path exceeds Windows query limit");
        Pointer value = api.CreateFileW(new WString(name), READ_ATTRIBUTES, SHARE_READ_WRITE,
                null, OPEN_EXISTING, OPEN_REPARSE_POINT, null);
        if (value == null || Pointer.nativeValue(value) == -1L)
            throw failure(file, "CreateFileW failed (Windows error " + api.GetLastError() + ")");
        return new Handle(value, file, api);
    }

    private static Observation observe(Handle handle, Path path, WinApi api) throws IOException {
        if (api.GetFileType(handle.value) != 1) throw failure(path, "handle is not a disk file");
        // BY_HANDLE_FILE_INFORMATION is thirteen DWORDs; FILE_ID_INFO is a ULONGLONG
        // volume serial followed by a 16-byte file identifier (Windows SDK ABI).
        try (Memory info = new Memory(52); Memory identity = new Memory(24)) {
            info.clear(); identity.clear();
            if (api.GetFileInformationByHandle(handle.value, info) == 0)
                throw failure(path, "GetFileInformationByHandle failed (Windows error " + api.GetLastError() + ")");
            if ((info.getInt(0) & DIRECTORY_OR_REPARSE) != 0)
                throw failure(path, "directory or reparse handle");
            if (api.GetFileInformationByHandleEx(handle.value, 18, identity, 24) == 0)
                throw failure(path, "FILE_ID_INFO unavailable (Windows error " + api.GetLastError() + ")");
            long links = Integer.toUnsignedLong(info.getInt(40));
            long size = (Integer.toUnsignedLong(info.getInt(32)) << 32)
                    | Integer.toUnsignedLong(info.getInt(36));
            if (links < 1 || links > Integer.MAX_VALUE || size < 0)
                throw failure(path, "invalid link count or size");
            return new Observation(identity.getByteArray(0,24), (int) links, size);
        }
    }

    private static void requireNotInterrupted(Path file) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw failure(file, "query interrupted");
    }

    private static IOException failure(Path file, String detail) {
        return new IOException("Cannot prove Windows exclusive physical storage: " + detail + ": " + file);
    }

    private record Observation(byte[] identity, int links, long size) { }

    private static final class Handle implements AutoCloseable {
        private final Pointer value;
        private final Path file;
        private final WinApi api;
        private Handle(Pointer value, Path file, WinApi api) {
            this.value=value; this.file=file; this.api=api;
        }
        public void close() throws IOException {
            if (api.CloseHandle(value) == 0)
                throw failure(file, "CloseHandle failed (Windows error " + api.GetLastError() + ")");
        }
    }

    interface WinApi extends StdCallLibrary {
        Pointer CreateFileW(WString name, int access, int share, Pointer security,
                            int disposition, int flags, Pointer template);
        int GetFileType(Pointer handle);
        int GetFileInformationByHandle(Pointer handle, Pointer information);
        int GetFileInformationByHandleEx(Pointer handle, int type, Pointer information, int size);
        int CloseHandle(Pointer handle);
        int GetLastError();
    }

    private static final class Backend {
        private static final WinApi API = Native.load("kernel32", WinApi.class);
    }
}
