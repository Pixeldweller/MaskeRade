package com.pixeldweller.maskerade.util;

import java.util.Locale;

/** Search in lists (veil list): case-insensitive, and separators do not count. */
public final class Search {

    private Search() {}

    /**
     * Does any field contain the query? Case is ignored, and so are separators: "falkenrath logistik" finds
     * "FalkenrathLogistik" and "falkenrath-logistik", "jwess" finds "jwessling".
     */
    public static boolean matches(String query, String... fields) {
        var q = query.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return true;
        var qKey = Words.key(q);
        for (var f : fields) {
            if (f == null || f.isEmpty()) continue;
            if (f.toLowerCase(Locale.ROOT).contains(q)) return true;
            if (!qKey.isBlank() && Words.key(f).contains(qKey)) return true;
        }
        return false;
    }
}
