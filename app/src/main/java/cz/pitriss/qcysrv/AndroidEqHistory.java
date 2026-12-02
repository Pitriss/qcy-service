package cz.pitriss.qcysrv;

import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.file.Path;

final class AndroidEqHistory {
    private AndroidEqHistory() {}

    static QcyEqEdit.History in(File filesDir) {
        return new QcyEqEdit.History(filesDir.toPath(), AndroidEqHistory::syncDirectory);
    }

    private static void syncDirectory(Path directory) throws IOException {
        FileDescriptor fd;
        try {
            fd = Os.open(directory.toString(), OsConstants.O_RDONLY | OsConstants.O_CLOEXEC
                    | OsConstants.O_NOFOLLOW | OsConstants.O_NONBLOCK, 0);
        } catch (ErrnoException ex) {
            throw failure("open", ex);
        }
        try (Closeable close = () -> closeDirectory(fd)) {
            // O_DIRECTORY is not available in the public Android SDK.
            try {
                if (!OsConstants.S_ISDIR(Os.fstat(fd).st_mode))
                    throw new IOException("snapshot directory check: expected a directory");
            } catch (ErrnoException ex) {
                throw failure("stat", ex);
            }
            try {
                Os.fsync(fd);
            } catch (ErrnoException ex) {
                throw failure("sync", ex);
            }
        }
    }

    private static void closeDirectory(FileDescriptor fd) throws IOException {
        try {
            Os.close(fd);
        } catch (ErrnoException ex) {
            throw failure("close", ex);
        }
    }

    private static IOException failure(String phase, ErrnoException cause) {
        return new IOException("snapshot directory " + phase + ": ErrnoException errno=" + cause.errno, cause);
    }
}
