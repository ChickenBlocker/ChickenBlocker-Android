package io.github.chickenblocker.videovault;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

public final class TimedVideoProvider extends DocumentsProvider {
    static final String AUTHORITY = "io.github.chickenblocker.videovault.documents";
    private static final String ROOT_ID = "protected-videos";
    private static final String DOCUMENT_ROOT = "root";
    private static final String[] DEFAULT_ROOT_PROJECTION = {
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES
    };
    private static final String[] DEFAULT_DOCUMENT_PROJECTION = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE
    };

    private Handler callbackHandler;

    @Override
    public boolean onCreate() {
        Context context = getContext();
        if (context == null) {
            return false;
        }
        videoRoot(context).mkdirs();
        HandlerThread thread = new HandlerThread("TimedVideoReads");
        thread.start();
        callbackHandler = new Handler(thread.getLooper());
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        MatrixCursor cursor = new MatrixCursor(resolveRootProjection(projection));
        Context context = requireContext();
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(DocumentsContract.Root.COLUMN_ROOT_ID, ROOT_ID);
        row.add(DocumentsContract.Root.COLUMN_MIME_TYPES, "video/*");
        row.add(DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_LOCAL_ONLY
                        | DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD);
        row.add(DocumentsContract.Root.COLUMN_ICON, android.R.drawable.ic_media_play);
        row.add(DocumentsContract.Root.COLUMN_TITLE, "Timed Video Vault");
        row.add(DocumentsContract.Root.COLUMN_SUMMARY,
                TimedAccess.isActive(context) ? "Access active" : "Locked");
        row.add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, DOCUMENT_ROOT);
        row.add(DocumentsContract.Root.COLUMN_AVAILABLE_BYTES, videoRoot(context).getFreeSpace());
        return cursor;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection)
            throws FileNotFoundException {
        MatrixCursor cursor = new MatrixCursor(resolveDocumentProjection(projection));
        includeFile(cursor, documentId, fileForId(documentId));
        return cursor;
    }

    @Override
    public Cursor queryChildDocuments(
            String parentDocumentId,
            String[] projection,
            String sortOrder
    ) throws FileNotFoundException {
        File parent = fileForId(parentDocumentId);
        if (!parent.isDirectory()) {
            throw new FileNotFoundException("Not a directory: " + parentDocumentId);
        }
        MatrixCursor cursor = new MatrixCursor(resolveDocumentProjection(projection));
        File[] children = parent.listFiles();
        if (children != null) {
            java.util.Arrays.sort(children, (left, right) ->
                    left.getName().compareToIgnoreCase(right.getName()));
            for (File child : children) {
                includeFile(cursor, idForFile(child), child);
            }
        }
        return cursor;
    }

    @Override
    public String getDocumentType(String documentId) throws FileNotFoundException {
        return mimeType(fileForId(documentId));
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        try {
            File parent = fileForId(parentDocumentId);
            File child = fileForId(documentId);
            String parentPath = parent.getCanonicalPath() + File.separator;
            return child.getCanonicalPath().startsWith(parentPath);
        } catch (IOException ignored) {
            return false;
        }
    }

    @Override
    public ParcelFileDescriptor openDocument(
            String documentId,
            String mode,
            CancellationSignal signal
    ) throws FileNotFoundException {
        Context context = requireContext();
        if (!"r".equals(mode) || !TimedAccess.isActive(context)) {
            throw new FileNotFoundException("Video access is locked");
        }
        File file = fileForId(documentId);
        if (!file.isFile()) {
            throw new FileNotFoundException("Not a video: " + documentId);
        }
        try {
            RandomAccessFile source = new RandomAccessFile(file, "r");
            StorageManager storage = context.getSystemService(StorageManager.class);
            return storage.openProxyFileDescriptor(
                    ParcelFileDescriptor.MODE_READ_ONLY,
                    new TimedReadCallback(context, source),
                    callbackHandler
            );
        } catch (IOException error) {
            throw new FileNotFoundException(error.getMessage());
        }
    }

    static File videoRoot(Context context) {
        File external = context.getExternalFilesDir(null);
        File base = external == null ? context.getFilesDir() : external;
        return new File(base, "videos");
    }

    private File fileForId(String documentId) throws FileNotFoundException {
        File root = videoRoot(requireContext());
        if (DOCUMENT_ROOT.equals(documentId)) {
            return root;
        }
        if (!documentId.startsWith("path:")) {
            throw new FileNotFoundException("Unknown document: " + documentId);
        }
        try {
            String relative = new String(
                    Base64.getUrlDecoder().decode(documentId.substring(5)),
                    StandardCharsets.UTF_8
            );
            File file = new File(root, relative);
            String rootPath = root.getCanonicalPath() + File.separator;
            if (!file.getCanonicalPath().startsWith(rootPath) || !file.exists()) {
                throw new FileNotFoundException("Unknown document: " + documentId);
            }
            return file;
        } catch (IllegalArgumentException | IOException error) {
            throw new FileNotFoundException("Invalid document: " + documentId);
        }
    }

    private String idForFile(File file) throws FileNotFoundException {
        try {
            String rootPath = videoRoot(requireContext()).getCanonicalPath() + File.separator;
            String path = file.getCanonicalPath();
            if (!path.startsWith(rootPath)) {
                throw new FileNotFoundException("File is outside the vault");
            }
            String relative = path.substring(rootPath.length());
            return "path:" + Base64.getUrlEncoder().withoutPadding().encodeToString(
                    relative.getBytes(StandardCharsets.UTF_8)
            );
        } catch (IOException error) {
            throw new FileNotFoundException(error.getMessage());
        }
    }

    private void includeFile(MatrixCursor cursor, String documentId, File file) {
        MatrixCursor.RowBuilder row = cursor.newRow();
        row.add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, documentId);
        row.add(DocumentsContract.Document.COLUMN_MIME_TYPE, mimeType(file));
        row.add(DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DOCUMENT_ROOT.equals(documentId) ? "Protected videos" : file.getName());
        row.add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file.lastModified());
        row.add(DocumentsContract.Document.COLUMN_FLAGS, 0);
        row.add(DocumentsContract.Document.COLUMN_SIZE, file.isFile() ? file.length() : null);
    }

    private static String mimeType(File file) {
        if (file.isDirectory()) {
            return DocumentsContract.Document.MIME_TYPE_DIR;
        }
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if ("mkv".equals(extension)) {
            return "video/x-matroska";
        }
        String detected = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
        return detected == null ? "video/*" : detected;
    }

    private static String[] resolveRootProjection(String[] projection) {
        return projection == null ? DEFAULT_ROOT_PROJECTION : projection;
    }

    private static String[] resolveDocumentProjection(String[] projection) {
        return projection == null ? DEFAULT_DOCUMENT_PROJECTION : projection;
    }

    private static final class TimedReadCallback extends ProxyFileDescriptorCallback {
        private final Context context;
        private final RandomAccessFile source;

        TimedReadCallback(Context context, RandomAccessFile source) {
            this.context = context.getApplicationContext();
            this.source = source;
        }

        @Override
        public long onGetSize() throws ErrnoException {
            requireAccess("getsize");
            try {
                return source.length();
            } catch (IOException error) {
                throw new ErrnoException("getsize", OsConstants.EIO, error);
            }
        }

        @Override
        public int onRead(long offset, int size, byte[] data) throws ErrnoException {
            requireAccess("read");
            try {
                source.seek(offset);
                int read = source.read(data, 0, size);
                return Math.max(0, read);
            } catch (IOException error) {
                throw new ErrnoException("read", OsConstants.EIO, error);
            }
        }

        @Override
        public void onRelease() {
            try {
                source.close();
            } catch (IOException ignored) {
                // The descriptor is already being released.
            }
        }

        private void requireAccess(String operation) throws ErrnoException {
            if (!TimedAccess.isActive(context)) {
                throw new ErrnoException(operation, OsConstants.EACCES);
            }
        }
    }
}
