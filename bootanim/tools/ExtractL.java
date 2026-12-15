import java.nio.file.*; import java.util.*;
/** Lists the Russian literal of every L("ru", "uk") call (raw Kotlin source, ${...} kept). */
public class ExtractL {
    static int lit(String s, int i, StringBuilder out) { // s[i] == '"'; returns index after closing quote
        i++;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\') { out.append(c).append(s.charAt(i + 1)); i += 2; continue; }
            if (c == '"') return i + 1;
            if (c == '$' && i + 1 < s.length() && s.charAt(i + 1) == '{') {
                int depth = 0; int j = i + 1;
                do { char d = s.charAt(j); if (d == '{') depth++; else if (d == '}') depth--; else if (d == '"') { StringBuilder tmp = new StringBuilder(); int e = lit(s, j, tmp); out.append(s, j, e); j = e; continue; } out.append(d); j++; } while (depth > 0);
                out.insert(out.length() - (j - i - 1), '$'); i = j; continue;
            }
            out.append(c); i++;
        }
        return i;
    }
    public static void main(String[] a) throws Exception {
        Set<String> seen = new LinkedHashSet<>();
        for (String f : a) {
            String s = new String(Files.readAllBytes(Paths.get(f)), "UTF-8");
            for (int i = 0; (i = s.indexOf("L(\"", i)) >= 0; ) {
                char prev = i > 0 ? s.charAt(i - 1) : ' ';
                if (Character.isLetterOrDigit(prev) || prev == '_') { i++; continue; }
                StringBuilder b = new StringBuilder(); int e = lit(s, i + 2, b);
                seen.add(b.toString()); i = e;
            }
        }
        StringBuilder o = new StringBuilder();
        for (String x : seen) o.append(x).append('\n');
        Files.write(Paths.get(a.length > 0 ? a[0] : "ru.txt"), o.toString().getBytes("UTF-8"));
        System.out.println(seen.size() + " strings, templated: " + seen.stream().filter(x -> x.contains("$")).count());
    }
}
