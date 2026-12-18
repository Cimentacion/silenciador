package app.silenciador;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class MainActivity extends Activity {

    private static final int BG = Color.rgb(11, 20, 26);
    private static final int CARD = Color.rgb(32, 44, 51);
    private static final int GREEN = Color.rgb(37, 211, 102);
    private static final int TEXT = Color.rgb(233, 237, 239);
    private static final int DIM = Color.rgb(134, 150, 160);
    private static final int RED = Color.rgb(241, 92, 109);

    private float dp;
    private LinearLayout root;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        dp = getResources().getDisplayMetrics().density;
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        build();
    }

    // ---------------------------------------------------------------- interfaz

    private int px(float v) {
        return Math.round(v * dp);
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(0, 1.15f);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g = new GradientDrawable();
        g.setColor(CARD);
        g.setCornerRadius(px(14));
        c.setBackground(g);
        c.setPadding(px(16), px(14), px(16), px(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = px(12);
        c.setLayoutParams(lp);
        root.addView(c);
        return c;
    }

    private Button button(String s, boolean primary, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(s);
        bt.setAllCaps(false);
        bt.setTextColor(primary ? BG : TEXT);
        GradientDrawable g = new GradientDrawable();
        g.setColor(primary ? GREEN : Color.rgb(52, 66, 74));
        g.setCornerRadius(px(20));
        bt.setBackground(g);
        bt.setPadding(px(14), 0, px(14), 0);
        bt.setMinHeight(px(40));
        bt.setMinimumHeight(px(40));
        bt.setOnClickListener(l);
        return bt;
    }

    private void spacer(LinearLayout parent, int h) {
        View v = new View(this);
        parent.addView(v, new LinearLayout.LayoutParams(1, px(h)));
    }

    private void build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(px(16), px(20), px(16), px(32));
        sv.addView(root);

        root.addView(text("Silenciador de grupos", 24, TEXT, true));
        TextView sub = text("Oculta en WhatsApp los mensajes de quien tú elijas, dentro de los grupos que compartís. "
                + "Ves los tuyos y los del resto; los suyos no, ni aunque te mencione.", 14, DIM, false);
        sub.setPadding(0, px(6), 0, 0);
        root.addView(sub);

        buildPermissions();
        buildBlocked();
        buildOptions();
        buildDiagnostics();

        setContentView(sv);
    }

    // ---------------------------------------------------------------- permisos

    private boolean accessibilityOn() {
        String s = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (s == null) return false;
        String me = new ComponentName(this, HiderService.class).flattenToString();
        String meShort = new ComponentName(this, HiderService.class).flattenToShortString();
        for (String part : s.split(":")) {
            if (part.equalsIgnoreCase(me) || part.equalsIgnoreCase(meShort)) return true;
        }
        return false;
    }

    private boolean listenerOn() {
        String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(getPackageName());
    }

    private void permRow(LinearLayout c, String name, boolean on, String btn, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, px(6), 0, px(6));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(text(name, 15, TEXT, false));
        col.addView(text(on ? "● Activado" : "● Desactivado", 13, on ? GREEN : RED, false));
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
        if (!on) row.addView(button(btn, true, l));
        c.addView(row);
    }

    private void buildPermissions() {
        LinearLayout c = card();
        c.addView(text("1 · Permisos", 17, TEXT, true));
        boolean acc = accessibilityOn();
        boolean lis = listenerOn();

        permRow(c, "Tapar mensajes en pantalla\n(Accesibilidad)", acc, "Activar",
                v -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        permRow(c, "Filtrar notificaciones y menciones\n(Acceso a notificaciones)", lis, "Activar",
                v -> open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));

        if (!acc || !lis) {
            TextView hint = text("Si Android no te deja activarlo («ajuste restringido»): pulsa el botón de abajo, "
                    + "toca ⋮ arriba a la derecha → «Permitir ajustes restringidos», y vuelve a intentarlo. "
                    + "En Xiaomi, activa también «Inicio automático» y quita la restricción de batería.", 13, DIM, false);
            hint.setPadding(0, px(8), 0, px(8));
            c.addView(hint);
            c.addView(button("Abrir información de la app", false, v -> {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                open(i);
            }));
        }
    }

    // ---------------------------------------------------------------- bloqueados

    private void buildBlocked() {
        LinearLayout c = card();
        c.addView(text("2 · Personas bloqueadas", 17, TEXT, true));
        TextView hint = text("Escribe el nombre tal como sale encima de sus mensajes en el grupo "
                + "(el nombre que tienes guardado, su «~nombre» o su número).", 13, DIM, false);
        hint.setPadding(0, px(4), 0, px(8));
        c.addView(hint);

        LinearLayout add = new LinearLayout(this);
        add.setOrientation(LinearLayout.HORIZONTAL);
        add.setGravity(Gravity.CENTER_VERTICAL);
        EditText et = new EditText(this);
        et.setHint("Nombre o número");
        et.setTextColor(TEXT);
        et.setHintTextColor(DIM);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        add.addView(et, new LinearLayout.LayoutParams(0, -2, 1));
        Runnable doAdd = () -> {
            String s = et.getText().toString().trim();
            if (s.isEmpty()) return;
            Store.addBlocked(this, s);
            build();
        };
        et.setOnEditorActionListener((v, id, ev) -> {
            doAdd.run();
            return true;
        });
        add.addView(button("Añadir", true, v -> doAdd.run()));
        c.addView(add);

        List<String> bl = Store.blocked(this);
        if (bl.isEmpty()) {
            TextView none = text("Nadie bloqueado todavía.", 14, DIM, false);
            none.setPadding(0, px(10), 0, 0);
            c.addView(none);
        }
        for (String name : bl) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, px(8), 0, 0);
            row.addView(text("🚫  " + name, 16, TEXT, false), new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(button("Quitar", false, v -> {
                Store.removeBlocked(this, name);
                build();
            }));
            c.addView(row);
        }

        // Nombres vistos en tus grupos, para añadirlos con un toque y sin erratas.
        List<String> rec = Store.recent(this);
        List<String> blNorm = Store.blockedNorm(this);
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        int shown = 0;
        for (String r : rec) {
            if (Store.matches(r, blNorm)) continue;
            Button bt = button("+ " + r, false, v -> {
                Store.addBlocked(this, r);
                build();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = px(8);
            chips.addView(bt, lp);
            shown++;
        }
        if (shown > 0) {
            TextView t = text("Vistos hace poco en tus grupos (toca para bloquear):", 13, DIM, false);
            t.setPadding(0, px(14), 0, px(6));
            c.addView(t);
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(chips);
            c.addView(hs);
        }
    }

    // ---------------------------------------------------------------- opciones

    private void check(LinearLayout c, String label, String desc, String key) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(TEXT);
        cb.setTextSize(15);
        cb.setChecked(Store.flag(this, key));
        cb.setButtonTintList(android.content.res.ColorStateList.valueOf(GREEN));
        cb.setOnCheckedChangeListener((v, on) -> Store.setFlag(this, key, on));
        c.addView(cb);
        if (desc != null) {
            TextView d = text(desc, 12.5f, DIM, false);
            d.setPadding(px(32), 0, 0, px(6));
            c.addView(d);
        }
    }

    private void buildOptions() {
        LinearLayout c = card();
        c.addView(text("3 · Opciones", 17, TEXT, true));
        spacer(c, 4);
        check(c, "Silenciador activado", "Desmárcalo para pausarlo sin perder la lista.", Store.K_ENABLED);
        check(c, "En duda, ocultar",
                "Si al subir por el chat aún no se ve de quién es una tanda de mensajes, se tapa hasta que aparezca el nombre.",
                Store.K_DOUBT);
        check(c, "Tapar también sus mensajes citados",
                "Cuando otro responde citando un mensaje suyo, se tapa la cita (la respuesta se sigue viendo).",
                Store.K_QUOTES);
        check(c, "Tapar su vista previa en la lista de chats",
                "La línea «Nombre: mensaje» debajo del nombre del grupo.", Store.K_PREVIEWS);
        check(c, "Mostrar «· oculto ·» en los huecos", null, Store.K_LABEL);
        check(c, "Tapar y bloquear los botones de Meta AI y Muse",
                "Los botones redondos flotantes de WhatsApp. Se tapan y no responden aunque los toques.",
                Store.K_AI);
        check(c, "Reemitir todos los grupos",
                "Para que un bloqueado no te haga sonar el móvil NUNCA: activa esto y pon en silencio las notificaciones "
                        + "de grupos de WhatsApp. El aviso con sonido lo dará esta app, solo para los demás.",
                Store.K_REPOST_ALL);
        Button wa = button("Ajustes de notificaciones de WhatsApp", false, v -> {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
            i.putExtra(Settings.EXTRA_APP_PACKAGE, "com.whatsapp");
            open(i);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = px(6);
        c.addView(wa, lp);
    }

    // ---------------------------------------------------------------- diagnóstico

    private void buildDiagnostics() {
        LinearLayout c = card();
        c.addView(text("4 · Si algo no se tapa bien", 17, TEXT, true));
        TextView d = text("Activa el modo diagnóstico y entra en el grupo: verás marcos rojos (tapado), verdes (visible) "
                + "y amarillos (no se sabe de quién es). Luego vuelve aquí y comparte el volcado: con eso se ajusta "
                + "la app si WhatsApp cambia su diseño.", 13, DIM, false);
        d.setPadding(0, px(4), 0, px(4));
        c.addView(d);
        check(c, "Modo diagnóstico", null, Store.K_DIAG);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        Button share = button("Compartir volcado", false, v -> shareDump());
        Button copy = button("Copiar", false, v -> {
            String s = readDump();
            if (s == null) return;
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            cm.setPrimaryClip(ClipData.newPlainText("volcado", s));
            Toast.makeText(this, "Copiado", Toast.LENGTH_SHORT).show();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = px(8);
        row.addView(share, lp);
        row.addView(copy);
        c.addView(row);

        TextView ver = text("Versión " + versionName(), 12, DIM, false);
        ver.setGravity(Gravity.CENTER);
        ver.setPadding(0, px(18), 0, 0);
        root.addView(ver, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private String readDump() {
        File f = new File(getFilesDir(), Store.DUMP_FILE);
        if (!f.exists()) {
            Toast.makeText(this, "Aún no hay volcado: activa el diagnóstico y abre un grupo en WhatsApp",
                    Toast.LENGTH_LONG).show();
            return null;
        }
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 200_000)];
            int n = in.read(buf);
            return new String(buf, 0, Math.max(n, 0), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    private void shareDump() {
        String s = readDump();
        if (s == null) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_SUBJECT, "Volcado Silenciador");
        i.putExtra(Intent.EXTRA_TEXT, s);
        open(Intent.createChooser(i, "Compartir volcado"));
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "No se pudo abrir ese ajuste en este móvil", Toast.LENGTH_SHORT).show();
        }
    }
}
