package app.silenciador;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Ajustes compartidos y comparación de nombres. */
final class Store {
    static final String PREFS = "cfg";

    static final String K_BLOCKED = "bloqueados";      // un nombre por línea
    static final String K_RECENT = "recientes";        // nombres vistos en grupos
    static final String K_GROUPS = "grupos";           // títulos de chats que son grupos
    static final String K_ENABLED = "activo";
    static final String K_DOUBT = "ocultar_dudosos";
    static final String K_QUOTES = "ocultar_citas";
    static final String K_PREVIEWS = "ocultar_vistas_previas";
    static final String K_LABEL = "mostrar_etiqueta";
    static final String K_AI = "tapar_meta_ai";
    static final String K_REPOST_ALL = "reemitir_todo";
    static final String K_DIAG = "diagnostico";

    static final String DUMP_FILE = "volcado.txt";

    private Store() {}

    static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static boolean flag(Context c, String key, boolean def) {
        return prefs(c).getBoolean(key, def);
    }

    static void setFlag(Context c, String key, boolean v) {
        prefs(c).edit().putBoolean(key, v).apply();
    }

    static boolean defaultFor(String key) {
        switch (key) {
            case K_ENABLED:
            case K_DOUBT:
            case K_QUOTES:
            case K_PREVIEWS:
            case K_LABEL:
            case K_AI:
                return true;
            default:
                return false;
        }
    }

    static boolean flag(Context c, String key) {
        return flag(c, key, defaultFor(key));
    }

    // ---------- lista de bloqueados ----------

    static List<String> list(Context c, String key) {
        String raw = prefs(c).getString(key, "");
        List<String> out = new ArrayList<>();
        for (String s : raw.split("\n")) {
            s = s.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    static void saveList(Context c, String key, List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s.replace('\n', ' ').trim());
        }
        prefs(c).edit().putString(key, sb.toString()).apply();
    }

    static List<String> blocked(Context c) {
        return list(c, K_BLOCKED);
    }

    static void addBlocked(Context c, String name) {
        name = name.trim();
        if (name.isEmpty()) return;
        List<String> l = blocked(c);
        String n = norm(name);
        for (String s : l) if (norm(s).equals(n)) return;
        l.add(name);
        saveList(c, K_BLOCKED, l);
    }

    static void removeBlocked(Context c, String name) {
        List<String> l = blocked(c);
        l.remove(name);
        saveList(c, K_BLOCKED, l);
    }

    /** Versión normalizada de la lista, para comparar rápido. */
    static List<String> blockedNorm(Context c) {
        List<String> out = new ArrayList<>();
        for (String s : blocked(c)) {
            String n = norm(s);
            if (!n.isEmpty()) out.add(n);
        }
        return out;
    }

    // ---------- nombres vistos recientemente ----------

    static void addRecent(Context c, CharSequence name) {
        if (name == null) return;
        String s = name.toString().replace('\n', ' ').trim();
        if (s.isEmpty() || s.length() > 60) return;
        List<String> l = list(c, K_RECENT);
        String n = norm(s);
        for (int i = 0; i < l.size(); i++) {
            if (norm(l.get(i)).equals(n)) {
                if (i == 0) return;          // ya es el primero: nada que guardar
                l.remove(i);
                break;
            }
        }
        l.add(0, s);
        while (l.size() > 40) l.remove(l.size() - 1);
        saveList(c, K_RECENT, l);
    }

    static List<String> recent(Context c) {
        return list(c, K_RECENT);
    }

    // ---------- comparación de nombres ----------

    /** Minúsculas, sin tildes, sin "~", sin "@", sin caracteres invisibles. */
    static String norm(CharSequence cs) {
        if (cs == null) return "";
        String s = cs.toString();
        s = s.replaceAll("[\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\u00a0\\ufeff]", " ");
        s = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        s = s.toLowerCase(Locale.ROOT).replace('~', ' ').replace('@', ' ');
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    private static String digits(String s) {
        return s.replaceAll("\\D", "");
    }

    /** ¿Parece un número de teléfono? (casi todo dígitos) */
    private static boolean isPhone(String n) {
        String d = digits(n);
        String compact = n.replaceAll("[\\s+()\\-.]", "");
        return d.length() >= 7 && d.length() == compact.length();
    }

    /** ¿El nombre visto en pantalla corresponde a alguno de la lista (ya normalizada)? */
    static boolean matches(CharSequence seen, List<String> blockedNorm) {
        if (seen == null || blockedNorm.isEmpty()) return false;
        String n = norm(seen);
        if (n.isEmpty()) return false;
        boolean phone = isPhone(n);
        String dn = phone ? digits(n) : null;
        for (String b : blockedNorm) {
            if (n.equals(b)) return true;
            if (phone && isPhone(b)) {
                String db = digits(b);
                String a9 = dn.length() > 9 ? dn.substring(dn.length() - 9) : dn;
                String b9 = db.length() > 9 ? db.substring(db.length() - 9) : db;
                if (a9.equals(b9)) return true;
            }
        }
        return false;
    }
}
