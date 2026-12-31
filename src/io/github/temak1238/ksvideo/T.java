// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.util.Locale;

/** German or English text, by the language of the device. */
final class T {
    private T() {}

    static String s(String de, String en) {
        return "de".equals(Locale.getDefault().getLanguage()) ? de : en;
    }
}
