package com.md2docu.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class FontFamilies {
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M}\\p{N}_. -]+");
    private static final Set<String> GENERIC = Set.of("serif", "sans-serif", "monospace", "cursive", "fantasy");

    private FontFamilies() {}

    public static List<String> parse(String value) {
        List<String> names = new ArrayList<>();
        for (String part : value.split(",", -1)) {
            String name = part.strip();
            if (name.length() >= 2 && ((name.startsWith("'") && name.endsWith("'"))
                || (name.startsWith("\"") && name.endsWith("\"")))) {
                name = name.substring(1, name.length() - 1).strip();
            }
            if (name.isEmpty() || !NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("본문 글꼴은 유효한 글꼴 이름을 쉼표로 구분해 지정해야 합니다.");
            }
            names.add(name);
        }
        return names;
    }

    public static String toCss(List<String> names) {
        return names.stream()
            .map(name -> GENERIC.contains(name.toLowerCase(Locale.ROOT)) ? name.toLowerCase(Locale.ROOT) : "'" + name + "'")
            .collect(Collectors.joining(", "));
    }
}
