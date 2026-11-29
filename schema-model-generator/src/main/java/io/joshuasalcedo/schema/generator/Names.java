package io.joshuasalcedo.schema.generator;

import java.util.Locale;
import java.util.Set;

/** The name conversions every reader and writer shares, so a name read from one format writes back the same. */
public final class Names {

    private static final Set<String> JAVA_KEYWORDS = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "record", "var", "yield", "true",
            "false", "null");

    private Names() {
    }

    /**
     * {@code order_line}, {@code order-line} or {@code OrderLine} to {@code orderLine}.
     *
     * @param name a name
     * @return it in lower camel case
     */
    public static String camel(String name) {
        String pascal = pascal(name);
        return pascal.isEmpty() ? pascal : Character.toLowerCase(pascal.charAt(0)) + pascal.substring(1);
    }

    /**
     * {@code order_line}, {@code order-line} or {@code orderLine} to {@code OrderLine}.
     *
     * @param name a name
     * @return it in upper camel case
     */
    public static String pascal(String name) {
        StringBuilder out = new StringBuilder();
        boolean up = true;
        for (char c : name.toCharArray()) {
            if (!Character.isLetterOrDigit(c)) {
                up = true;
            } else {
                out.append(up ? Character.toUpperCase(c) : c);
                up = false;
            }
        }
        return out.toString();
    }

    /**
     * {@code orderLine}, {@code OrderLine} or {@code order-line} to {@code order_line}.
     *
     * @param name a name
     * @return it in snake case
     */
    public static String snake(String name) {
        return name.replaceAll("([a-z0-9])([A-Z])", "$1_$2").replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "").toLowerCase(Locale.ROOT);
    }

    /**
     * A plural for table and path names: {@code category} to {@code categories}, {@code bus} to {@code buses}.
     *
     * @param word a singular noun
     * @return its plural
     */
    public static String plural(String word) {
        if (word.matches(".*[^aeiou]y")) {
            return word.substring(0, word.length() - 1) + "ies";
        }
        if (word.matches(".*(s|x|z|ch|sh)")) {
            return word + "es";
        }
        return word + "s";
    }

    /**
     * The singular of a table name: {@code categories} to {@code category}, {@code order_lines} to
     * {@code order_line}; a word that does not look plural is kept.
     *
     * @param word a plural noun
     * @return its singular
     */
    public static String singular(String word) {
        String irregular = switch (word) {
            case "people" -> "person";
            case "children" -> "child";
            case "men" -> "man";
            case "women" -> "woman";
            case "data" -> "datum";
            default -> null;
        };
        if (irregular != null) {
            return irregular;
        }
        if (word.matches(".*[^aeiou]ies")) {
            return word.substring(0, word.length() - 3) + "y";
        }
        if (word.matches(".*(sses|xes|zes|ches|shes)")) {
            return word.substring(0, word.length() - 2);
        }
        if (word.matches(".*[^s]s") && !word.endsWith("us") && !word.endsWith("is")) {
            return word.substring(0, word.length() - 1);
        }
        return word;
    }

    /**
     * A name usable as a Java identifier: keywords get an underscore, a leading digit one in front.
     *
     * @param name a field or type name
     * @return a valid identifier
     */
    public static String javaIdentifier(String name) {
        String id = name.replaceAll("[^A-Za-z0-9_$]", "_");
        if (id.isEmpty() || Character.isDigit(id.charAt(0))) {
            id = "_" + id;
        }
        return JAVA_KEYWORDS.contains(id) ? id + "_" : id;
    }
}
