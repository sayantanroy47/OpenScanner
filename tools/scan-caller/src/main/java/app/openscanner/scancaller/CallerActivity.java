// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.scancaller;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;

/**
 * Sends each intent OpenScanner answers and logs what comes back (M1 plan 1.13-07, spike S10).
 *
 * Every request is a button; every outcome is one line under the tag {@code ScanCaller}:
 * {@code request=<name> result=<code> data=<uri> bytes=<n> head=<first bytes>}. A harness starts this activity with an extra
 * {@code request} naming the one to send, so nothing needs tapping.
 */
public class CallerActivity extends Activity {
    private static final String TAG = "ScanCaller";
    private static final int REQUEST_CODE = 7;
    private static final String SCAN = "app.openscanner.action.SCAN";
    private static final String[] REQUESTS = {
        "scan_pdf", "scan_image", "scan_capped", "image_capture", "image_capture_output",
        "get_content_image", "get_content_pdf", "open_document_pdf", "get_content_text",
    };

    /** The package of the scanner under test; the debug build installs as app.openscanner.debug. */
    private String scanner = "app.openscanner.debug";
    private String pending;
    private File output;
    private TextView status;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String named = getIntent().getStringExtra("scanner");
        if (named != null) scanner = named;

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        status.setText("Choose a request");
        column.addView(status);
        for (final String name : REQUESTS) {
            Button button = new Button(this);
            button.setText(name);
            button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    send(name);
                }
            });
            column.addView(button);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(column);
        setContentView(scroll);

        String automatic = getIntent().getStringExtra("request");
        if (automatic != null && state == null) send(automatic);
    }

    private void send(String name) {
        pending = name;
        Intent intent;
        switch (name) {
            case "scan_pdf":
                intent = new Intent(SCAN).putExtra("app.openscanner.extra.FORMAT", "pdf");
                break;
            case "scan_image":
                intent = new Intent(SCAN).putExtra("app.openscanner.extra.FORMAT", "image");
                break;
            case "scan_capped":
                intent = new Intent(SCAN).putExtra("app.openscanner.extra.MAX_BYTES", 200000L)
                        .putExtra("app.openscanner.extra.MODE", "receipt");
                break;
            case "image_capture":
                intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                break;
            case "image_capture_output":
                output = new File(getCacheDir(), "caller-output.jpg");
                Uri uri = Uri.parse("content://" + CallerProvider.AUTHORITY + "/caller-output.jpg");
                intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri);
                intent.setClipData(ClipData.newRawUri("output", uri));
                intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                break;
            case "get_content_image":
                intent = open(Intent.ACTION_GET_CONTENT, "image/*");
                break;
            case "get_content_pdf":
                intent = open(Intent.ACTION_GET_CONTENT, "application/pdf");
                break;
            case "open_document_pdf":
                intent = open(Intent.ACTION_OPEN_DOCUMENT, "application/pdf");
                break;
            case "get_content_text":
                intent = open(Intent.ACTION_GET_CONTENT, "text/plain");
                break;
            default:
                Log.i(TAG, "request=" + name + " unknown");
                return;
        }
        // The scanner is addressed by package: the harness tests OpenScanner, not whichever app a chooser would pick.
        intent.setPackage(scanner);
        try {
            startActivityForResult(intent, REQUEST_CODE);
        } catch (ActivityNotFoundException notFound) {
            Log.i(TAG, "request=" + name + " result=NOT_FOUND");
            status.setText(name + ": nothing answers it");
        }
    }

    private Intent open(String action, String type) {
        return new Intent(action).setType(type).addCategory(Intent.CATEGORY_OPENABLE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CODE) return;
        Uri uri = data == null ? null : data.getData();
        long bytes = -1;
        String head = "";
        try {
            InputStream in = null;
            if (uri != null) {
                in = getContentResolver().openInputStream(uri);
            } else if (output != null && output.isFile()) {
                in = new FileInputStream(output);
            }
            if (in != null) {
                byte[] buffer = new byte[5];
                int read = in.read(buffer);
                head = new String(buffer, 0, Math.max(read, 0), "ISO-8859-1").replaceAll("[^\\x20-\\x7E]", ".");
                long total = Math.max(read, 0);
                byte[] more = new byte[8192];
                int n;
                while ((n = in.read(more)) > 0) total += n;
                bytes = total;
                in.close();
            }
        } catch (Exception failure) {
            head = "UNREADABLE:" + failure.getClass().getSimpleName();
        }
        boolean thumbnail = data != null && data.hasExtra("data");
        int pages = data == null ? -1 : data.getIntExtra("app.openscanner.extra.PAGES", -1);
        String line = "request=" + pending + " result=" + resultCode + " data=" + uri + " bytes=" + bytes
                + " head=" + head + " thumbnail=" + thumbnail + " pages=" + pages;
        Log.i(TAG, line);
        status.setText(line);
    }
}
