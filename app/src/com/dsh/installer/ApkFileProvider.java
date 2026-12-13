package com.dsh.installer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.HashMap;
import java.util.Map;

/**
 * 极简 FileProvider：把本地文件暴露成 content:// URI，供其它应用（如 MT 管理器）读取。
 *
 * 本工程不依赖 AndroidX，所以自己实现一份。只做三件事：
 *   1. getUriForFile() 把 File 映射成 content URI（用 root 的相对路径当后缀）；
 *   2. openFile() 按 URI 反查真实文件并以只读方式打开；
 *   3. query() 响应 OpenableColumns（MT 之类的文件管理器会先查文件名和大小）。
 *
 * 安全约束：只允许访问通过 getUriForFile 登记过的文件，不接受任意路径拼接，
 * 避免变成「谁都能读应用任意文件」的洞。
 */
public class ApkFileProvider extends ContentProvider {

    public static final String AUTHORITY_SUFFIX = ".apkprovider";

    /** token -> 绝对路径。用一次性随机 token，避免外部构造出其它路径。 */
    private static final Map<String, String> SHARED = new HashMap<String, String>();

    private static String authorityOf(Context ctx) {
        return ctx.getPackageName() + AUTHORITY_SUFFIX;
    }

    /**
     * 生成可给外部读取的 content URI。
     * 只登记文件本身，不暴露目录；同一个文件重复调用返回同一 URI。
     */
    public static Uri getUriForFile(Context ctx, String authority, File file) {
        String path = file.getAbsolutePath();
        synchronized (SHARED) {
            for (Map.Entry<String, String> e : SHARED.entrySet()) {
                if (e.getValue().equals(path)) {
                    return Uri.parse("content://" + authority + "/" + e.getKey());
                }
            }
            String token = Long.toHexString(System.nanoTime())
                    + Integer.toHexString(path.hashCode());
            SHARED.put(token, path);
            return Uri.parse("content://" + authority + "/" + token);
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolve(Uri uri) {
        String token = uri.getLastPathSegment();
        if (token == null) return null;
        String path;
        synchronized (SHARED) {
            path = SHARED.get(token);
        }
        if (path == null) return null;
        File f = new File(path);
        return f.exists() ? f : null;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null) throw new FileNotFoundException("未共享的文件: " + uri);
        // 只给只读，忽略外部传入的写模式
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        File f = resolve(uri);
        if (f == null) return null;

        String[] cols = projection != null ? projection
                : new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE };
        MatrixCursor c = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = f.getName();
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = f.length();
            } else {
                row[i] = null;
            }
        }
        c.addRow(row);
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
