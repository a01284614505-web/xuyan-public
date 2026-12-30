package me.rerere.rikkahub.data.repository;

import java.net.URI;
import java.util.Locale;

/** Decode once. Never pass a rejected local link to an external intent. */
public final class WorkspaceLink {
    private WorkspaceLink() {}

    public static String path(String link) {
        if (link.length() > 8192) throw new IllegalArgumentException();
        String raw = link.regionMatches(true, 0, "sandbox:", 0, 8) ? link.substring(8) : link;
        if (!raw.startsWith("/") || raw.startsWith("//")) throw new IllegalArgumentException();
        URI uri = URI.create(raw);
        String encoded = uri.getRawPath().toLowerCase(Locale.ROOT);
        if (encoded.contains("%2f") || encoded.contains("%5c")) throw new IllegalArgumentException();
        String path = uri.getPath();
        for (String segment : path.substring(1).split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..") ||
                !segment.equals(segment.trim()) || segment.matches(".*%[a-fA-F0-9]{2}.*")) {
                throw new IllegalArgumentException();
            }
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (Character.isISOControl(c) || c == '\\' || c == '\ufffd' ||
                    Character.getType(c) == Character.FORMAT) throw new IllegalArgumentException();
            }
        }
        return path;
    }

    public static String relative(String link, String directory) {
        String path = path(link);
        String prefix = directory.equals("/") ? "/" : directory + "/";
        if (!directory.startsWith("/") || !path.startsWith(prefix)) throw new IllegalArgumentException();
        return path.substring(prefix.length());
    }
}
