// SPDX-License-Identifier: Apache-2.0
package io.github.temak1238.ksvideo;

import java.util.List;
import java.util.Map;

/**
 * Whose Plex library the kiosk shows. A new one is made for every change of the kiosk user, so the access of a
 * PIN-protected Plex user ends with it.
 */
final class Viewer {
    enum Kind {
        /** Nobody is assigned, so the signed-in Plex account counts for everyone. */
        ACCOUNT,
        /** The Plex user assigned to the active person. */
        USER,
        /** People are assigned, but not the active one. */
        NOBODY,
        /** Kiosk Satellite has not told yet who is active. */
        UNKNOWN
    }

    final Kind kind;
    /** Plex Home user ID, only for {@link Kind#USER}. */
    final String plexUser;
    /** Whether the parental lock counts for this person. */
    final boolean locks;
    /** Access to the server as this Plex user. Null until it was fetched, never saved. */
    volatile String token;

    private Viewer(Kind kind, String plexUser, boolean locks) {
        this.kind = kind;
        this.plexUser = plexUser;
        this.locks = locks;
    }

    /**
     * @param rows the "people" setting
     * @param person the active person entity, empty for a user without one or a guest, null while unknown
     */
    static Viewer of(Object rows, String person) {
        List<?> people = rows instanceof List ? (List<?>) rows : null;
        if (people == null || people.isEmpty()) return new Viewer(Kind.ACCOUNT, "", true);
        if (person == null) return new Viewer(Kind.UNKNOWN, "", true);
        for (Object o : people) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> row = (Map<?, ?>) o;
            String plex = text(row.get("plexUser"));
            if (person.isEmpty() || plex.isEmpty() || !person.equals(text(row.get("person")))) continue;
            return new Viewer(Kind.USER, plex, !Boolean.FALSE.equals(row.get("locks")));
        }
        // Never the main account: a child could reach it through any profile nobody thought of.
        return new Viewer(Kind.NOBODY, "", true);
    }

    boolean same(Viewer other) {
        return kind == other.kind && plexUser.equals(other.plexUser) && locks == other.locks;
    }

    private static String text(Object v) {
        return v == null ? "" : v.toString().trim();
    }
}
