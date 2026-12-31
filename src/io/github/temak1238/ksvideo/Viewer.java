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

    /** Stands for the Guest profile, where others have their person entity. */
    static final String GUEST = "guest";
    /** The choice "No videos" for guests. */
    static final String NONE = "none";

    final Kind kind;
    /** Plex Home user ID, only for {@link Kind#USER}. */
    final String plexUser;
    /** The person entity of an adult, whose Google account counts. Empty for everyone the lock applies to. */
    final String adult;
    /** Whether the parental lock counts for this person. */
    final boolean locks;
    /** Access to the server as this Plex user. Null until it was fetched, never saved. */
    volatile String token;
    /** Name of the Plex user, known together with the token. */
    volatile String name;

    private Viewer(Kind kind, String plexUser, boolean locks) {
        this(kind, plexUser, locks, "");
    }

    private Viewer(Kind kind, String plexUser, boolean locks, String adult) {
        this.adult = adult;
        this.kind = kind;
        this.plexUser = plexUser;
        this.locks = locks;
    }

    /**
     * @param rows the "people" setting
     * @param guestUser the "guestUser" setting: a Plex user, {@link #NONE} or empty when nothing was chosen
     * @param person the active person entity, {@link #GUEST}, empty for a user without a person, null while unknown
     */
    static Viewer of(Object rows, String guestUser, String person) {
        List<?> people = rows instanceof List ? (List<?>) rows : null;
        boolean nobodyAssigned = people == null || people.isEmpty();
        if (nobodyAssigned && guestUser.isEmpty()) return new Viewer(Kind.ACCOUNT, "", true);
        if (person == null) return new Viewer(Kind.UNKNOWN, "", true);
        if (GUEST.equals(person)) {
            return guestUser.isEmpty() || NONE.equals(guestUser) ? new Viewer(Kind.NOBODY, "", true)
                : new Viewer(Kind.USER, guestUser, true);
        }
        if (nobodyAssigned) return new Viewer(Kind.ACCOUNT, "", true);
        for (Object o : people) {
            if (!(o instanceof Map)) continue;
            Map<?, ?> row = (Map<?, ?>) o;
            String plex = text(row.get("plexUser"));
            if (person.isEmpty() || plex.isEmpty() || !person.equals(text(row.get("person")))) continue;
            boolean locks = !Boolean.FALSE.equals(row.get("locks"));
            return new Viewer(Kind.USER, plex, locks, locks ? "" : person);
        }
        // Never the main account: a child could reach it through any profile nobody thought of.
        return new Viewer(Kind.NOBODY, "", true);
    }

    /** Whose Google account this viewer uses, or null for children and guests, who get none. */
    String googleAccount() {
        return kind == Kind.ACCOUNT ? "everyone" : kind == Kind.USER && !locks ? adult : null;
    }

    boolean same(Viewer other) {
        return adult.equals(other.adult) && kind == other.kind && plexUser.equals(other.plexUser) && locks == other.locks;
    }

    private static String text(Object v) {
        return v == null ? "" : v.toString().trim();
    }
}
