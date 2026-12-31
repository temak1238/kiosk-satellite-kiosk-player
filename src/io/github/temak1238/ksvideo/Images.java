// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/** Loads pictures from Plex in the size they are shown and keeps the latest ones in a small memory cache. */
final class Images {
    private final VideoPlugin plugin;
    private final ExecutorService loader = Executors.newFixedThreadPool(4);
    private final LruCache<String, Bitmap> cache =
        new LruCache<String, Bitmap>((int) Math.min(Runtime.getRuntime().maxMemory() / 10, 24 * 1024 * 1024)) {
            @Override protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount();
            }
        };

    Images(VideoPlugin plugin) {
        this.plugin = plugin;
    }

    /** Main thread. The view's tag tells which picture it waits for, since lists use views again. */
    void load(ImageView view, String path, int width, int height) {
        String key = path + "|" + width + "x" + height;
        if (key.equals(view.getTag()) && view.getDrawable() != null) return;
        view.setTag(key);
        view.setImageDrawable(null);
        if (path == null || path.isEmpty()) return;
        Bitmap known = cache.get(key);
        if (known != null) {
            view.setImageBitmap(known);
            return;
        }
        Viewer viewer = plugin.viewer;
        try {
            loader.execute(() -> {
                if (!key.equals(view.getTag())) return;
                try {
                    byte[] data;
                    if (path.startsWith("https://i.ytimg.com/")) {
                        data = PlexHttp.bytes("GET", path, Collections.emptyMap(), "image/*", 15000);
                    } else {
                        PlexServer s = plugin.server(viewer);
                        data = PlexHttp.bytes("GET", s.imageUrl(path, width, height),
                            PlexHttp.headers(s.clientId, s.token), "image/*", 15000);
                    }
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                    if (b == null) return;
                    plugin.ui(() -> {
                        if (viewer != plugin.viewer) return;
                        cache.put(key, b);
                        if (!key.equals(view.getTag())) return;
                        view.setImageBitmap(b);
                        view.setAlpha(0f);
                        view.animate().alpha(1f).setDuration(150);
                    });
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    // The tile keeps its plain background and title.
                }
            });
        } catch (RejectedExecutionException ignored) {
            // The plugin is stopping.
        }
    }

    void clear() {
        cache.evictAll();
    }

    void close() {
        loader.shutdownNow();
        cache.evictAll();
    }
}
