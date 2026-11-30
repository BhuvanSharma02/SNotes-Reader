package local.snotes.companion;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import android.webkit.WebResourceResponse;
import java.io.*;
import java.nio.charset.StandardCharsets;

final class PdfPages {
    static PdfRenderer open(File file) throws IOException {
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
        try { return new PdfRenderer(descriptor); }
        catch (IOException | RuntimeException error) { descriptor.close(); throw error; }
    }

    static WebResourceResponse response(File file, String path, File thumbnail) throws IOException {
        try (PdfRenderer pdf = open(file)) {
            if (path.equals("/pdf-count")) {
                return new WebResourceResponse("text/plain", "UTF-8", new ByteArrayInputStream(
                        Integer.toString(pdf.getPageCount()).getBytes(StandardCharsets.UTF_8)));
            }
            String[] parts = path.split("/");
            if (parts.length != 4) throw new IOException("Invalid PDF page request");
            int index = Integer.parseInt(parts[2]);
            int width = Math.max(320, Math.min(2400, Integer.parseInt(parts[3])));
            if (index < 0 || index >= pdf.getPageCount()) throw new IOException("Invalid page");
            try (PdfRenderer.Page page = pdf.openPage(index)) {
                float scale = Math.min((float) width / page.getWidth(), 3200f / page.getHeight());
                Bitmap bitmap = Bitmap.createBitmap(Math.max(1, Math.round(page.getWidth() * scale)),
                        Math.max(1, Math.round(page.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                try {
                    bitmap.eraseColor(Color.WHITE);
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    if (index == 0 && (!thumbnail.exists() || thumbnail.lastModified() < file.lastModified())) {
                        File dir = thumbnail.getParentFile();
                        if (dir.isDirectory() || dir.mkdirs()) {
                            Bitmap cover = Bitmap.createScaledBitmap(bitmap, 200,
                                    Math.min(500, Math.max(1, 200 * bitmap.getHeight() / bitmap.getWidth())), true);
                            try (FileOutputStream out = new FileOutputStream(thumbnail)) {
                                cover.compress(Bitmap.CompressFormat.JPEG, 85, out);
                            } finally { if (cover != bitmap) cover.recycle(); }
                        }
                    }
                    ByteArrayOutputStream encoded = new ByteArrayOutputStream();
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, encoded);
                    return new WebResourceResponse("image/png", null, new ByteArrayInputStream(encoded.toByteArray()));
                } finally { bitmap.recycle(); }
            }
        } catch (RuntimeException ex) { throw new IOException("Could not read PDF", ex); }
    }
}
