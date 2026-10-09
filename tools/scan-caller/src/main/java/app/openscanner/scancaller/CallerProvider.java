// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.scancaller;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * The caller's own files, handed to the scanner by content URI (M1 plan 1.13-07).
 *
 * A caller that names an output for {@code ACTION_IMAGE_CAPTURE} must give the scanner a {@code content://} URI it can write,
 * with a grant: Android refuses to send a {@code file://} URI to another app, and a harness that did would crash before it
 * reached the scanner. This is the smallest provider that does it: one folder, read and write, no listing.
 */
public class CallerProvider extends ContentProvider {
    public static final String AUTHORITY = "app.openscanner.scancaller.files";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File folder = getContext().getCacheDir();
        String name = uri.getLastPathSegment();
        // One folder, one level: a name with a separator in it is somebody trying to leave it.
        if (name == null || name.contains("/") || name.contains("..")) throw new FileNotFoundException(String.valueOf(uri));
        File file = new File(folder, name);
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode) | ParcelFileDescriptor.MODE_CREATE);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
