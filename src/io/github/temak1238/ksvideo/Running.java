// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import android.content.Context;
import android.view.View;
import java.util.Map;
import me.jxl.kiosk.plugins.KsTheme;

/** A video on screen, whatever plays it. Main thread only. */
interface Running {
    /** Who started it. */
    Viewer viewer();

    View createView(Context context, KsTheme theme);

    void destroyView(View view);

    void toggle();

    void pause();

    void kioskEvent(String event, Map<String, Object> payload);

    void release();
}
