package app.silenciador;

import android.accessibilityservice.AccessibilityService;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lee la pantalla de WhatsApp y tapa con una capa los mensajes de los bloqueados.
 *
 * En los grupos, WhatsApp solo pone el nombre del remitente en el PRIMER mensaje de cada
 * tanda seguida. Por eso se recorren las filas de arriba abajo arrastrando el último
 * remitente, y se recuerda cada mensaje ya identificado para cuando su nombre queda
 * fuera de pantalla al hacer scroll.
 */
public class HiderService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private static final int ST_UNKNOWN = 0, ST_BLOCKED = 1, ST_OK = 2;
    private static final java.util.regex.Pattern TICKS = java.util.regex.Pattern.compile(
            "(leido|entregado|enviado|pendiente|read|delivered|sent|pending)");

    private WindowManager wm;
    private OverlayView overlay;
    private final Handler h = new Handler(Looper.getMainLooper());
    private boolean scheduled;
    private long lastDump;

    private List<String> blocked = new ArrayList<>();
    private boolean enabled, hideDoubt, hideQuotes, hidePreviews, hideAi, diag;

    /** Botones flotantes de Meta AI / Muse: descripción o id que los delata. */
    private static final java.util.regex.Pattern AI_BTN = java.util.regex.Pattern.compile(
            "meta[ _]?ai|metaai|bonsai|\\bmuse\\b");
    /** Ventanitas táctiles que tapan esos botones y se tragan los toques. */
    private final List<BlockerView> blockers = new ArrayList<>();

    /** Mensaje (texto+hora) -> estado ya averiguado. */
    private final LinkedHashMap<String, Integer> cache = new LinkedHashMap<String, Integer>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> e) {
            return size() > 1500;
        }
    };
    private final Set<String> seenNames = new HashSet<>();

    private final Runnable scan = () -> {
        scheduled = false;
        try {
            doScan();
        } catch (Throwable t) {
            if (overlay != null) overlay.clear();
            setBlockers(Collections.emptyList());
        }
    };

    // ---------------------------------------------------------------- ciclo de vida

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        overlay = new OverlayView(this);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        try {
            wm.addView(overlay, lp);
        } catch (Exception ignored) {
        }
        loadPrefs();
        FilterService.loadGroups(this);
        Store.prefs(this).registerOnSharedPreferenceChangeListener(this);
    }

    @Override
    public void onDestroy() {
        Store.prefs(this).unregisterOnSharedPreferenceChangeListener(this);
        h.removeCallbacks(scan);
        setBlockers(Collections.emptyList());
        try {
            if (overlay != null) wm.removeView(overlay);
        } catch (Exception ignored) {
        }
        overlay = null;
        super.onDestroy();
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sp, String key) {
        if (Store.K_RECENT.equals(key) || Store.K_GROUPS.equals(key)) return;
        loadPrefs();
        cache.clear();
        schedule(0);
    }

    private void loadPrefs() {
        blocked = Store.blockedNorm(this);
        enabled = Store.flag(this, Store.K_ENABLED);
        hideDoubt = Store.flag(this, Store.K_DOUBT);
        hideQuotes = Store.flag(this, Store.K_QUOTES);
        hidePreviews = Store.flag(this, Store.K_PREVIEWS);
        hideAi = Store.flag(this, Store.K_AI);
        diag = Store.flag(this, Store.K_DIAG);
        if (overlay != null) overlay.setOptions(diag, Store.flag(this, Store.K_LABEL));
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (overlay == null) return;
        int t = e.getEventType();
        boolean wa = isWa(e.getPackageName());
        if (wa || t == AccessibilityEvent.TYPE_WINDOWS_CHANGED
                || t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || !overlay.isEmpty()) {
            // Al hacer scroll hay que recolocar los tapones cuanto antes.
            schedule(t == AccessibilityEvent.TYPE_VIEW_SCROLLED ? 0 : 40);
        }
    }

    @Override
    public void onInterrupt() {
    }

    private void schedule(long delay) {
        if (scheduled) {
            if (delay == 0) {
                h.removeCallbacks(scan);
                h.post(scan);
            }
            return;
        }
        scheduled = true;
        if (delay == 0) h.post(scan);
        else h.postDelayed(scan, delay);
    }

    static boolean isWa(CharSequence pkg) {
        if (pkg == null) return false;
        String p = pkg.toString();
        return p.equals("com.whatsapp") || p.equals("com.whatsapp.w4b");
    }

    // ---------------------------------------------------------------- escaneo

    private void doScan() {
        if (overlay == null) return;
        if (!enabled || (blocked.isEmpty() && !diag && !hideAi)) {
            overlay.clear();
            setBlockers(Collections.emptyList());
            return;
        }
        List<AccessibilityNodeInfo> roots = waRoots();
        if (roots.isEmpty()) {
            overlay.clear();
            setBlockers(Collections.emptyList());
            return;
        }

        int screenW = getResources().getDisplayMetrics().widthPixels;
        List<OverlayView.Box> boxes = new ArrayList<>();
        List<Rect> aiButtons = new ArrayList<>();

        for (AccessibilityNodeInfo root : roots) {
            String pkg = String.valueOf(root.getPackageName());

            // ¿Estamos dentro de un chat? Entonces se quita la notificación que dejamos de ese grupo.
            boolean inChat = false;
            String title = null;
            List<AccessibilityNodeInfo> titles = root.findAccessibilityNodeInfosByViewId(pkg + ":id/conversation_contact_name");
            if (titles != null && !titles.isEmpty()) {
                inChat = true;
                CharSequence tt = titles.get(0).getText();
                if (tt != null) {
                    title = tt.toString();
                    FilterService.clearTitle(title);
                }
            }
            if (!inChat) {
                List<AccessibilityNodeInfo> entry = root.findAccessibilityNodeInfosByViewId(pkg + ":id/entry");
                inChat = entry != null && !entry.isEmpty();
            }

            if (hideAi) scanAiButtons(root, aiButtons, screenW, 0);

            if (blocked.isEmpty()) continue;

            if (inChat) {
                // La lista de mensajes es la lista más grande de la pantalla del chat.
                List<AccessibilityNodeInfo> lists = new ArrayList<>();
                findLists(root, lists, 0);
                AccessibilityNodeInfo best = null;
                long bestArea = 0;
                Rect b = new Rect();
                for (AccessibilityNodeInfo l : lists) {
                    l.getBoundsInScreen(b);
                    long a = (long) b.width() * b.height();
                    if (a > bestArea) {
                        bestArea = a;
                        best = l;
                    }
                }
                if (best != null) scanList(best, title, boxes, screenW);
            } else if (hidePreviews) {
                scanPreviews(root, boxes, 0);
            }
        }

        overlay.setBoxes(boxes);
        setBlockers(aiButtons);

        if (diag && SystemClock.uptimeMillis() - lastDump > 2500) {
            lastDump = SystemClock.uptimeMillis();
            dump(roots);
        }
    }

    /** Ventanas de WhatsApp que están arriba del todo (la app y sus menús emergentes). */
    private List<AccessibilityNodeInfo> waRoots() {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        int screenH = getResources().getDisplayMetrics().heightPixels;
        boolean stopped = false;
        List<AccessibilityWindowInfo> ws;
        try {
            ws = getWindows();
        } catch (Exception e) {
            ws = Collections.emptyList();
        }
        Rect wb = new Rect();
        for (AccessibilityWindowInfo w : ws) {          // vienen de arriba a abajo
            int ty = w.getType();
            if (ty == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                    || ty == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                    || ty == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER) continue;
            if (ty == AccessibilityWindowInfo.TYPE_SYSTEM) {
                // La barra de estado es pequeña; si hay algo del sistema grande (cortinilla), paramos.
                w.getBoundsInScreen(wb);
                if (wb.height() > screenH / 3) {
                    stopped = true;
                    break;
                }
                continue;
            }
            if (ty == AccessibilityWindowInfo.TYPE_APPLICATION) {
                AccessibilityNodeInfo r = w.getRoot();
                if (r == null) continue;
                if (isWa(r.getPackageName())) {
                    roots.add(r);
                } else {
                    stopped = true;
                    break;
                }
            }
        }
        if (roots.isEmpty() && !stopped) {
            AccessibilityNodeInfo r = getRootInActiveWindow();
            if (r != null && isWa(r.getPackageName())) roots.add(r);
        }
        return roots;
    }

    private static String shortId(AccessibilityNodeInfo n) {
        String id = n.getViewIdResourceName();
        if (id == null) return null;
        int i = id.indexOf(":id/");
        return i >= 0 ? id.substring(i + 4) : id;
    }

    private static CharSequence textOf(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        return t;
    }

    private static void findLists(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 30) return;
        CharSequence cls = n.getClassName();
        if (cls != null) {
            String c = cls.toString();
            if (c.endsWith("ListView") || c.endsWith("RecyclerView")) {
                out.add(n);
                return;
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) findLists(n.getChild(i), out, depth + 1);
    }

    /** Lo que hay dentro de una fila de la conversación. */
    private static final class RowInfo {
        final List<CharSequence> names = new ArrayList<>();
        final List<AccessibilityNodeInfo> quoteTitles = new ArrayList<>();
        final StringBuilder key = new StringBuilder();
        boolean date, status, msgText;
        int contentLeft = Integer.MAX_VALUE;

        boolean isMessage() {
            return date || status || msgText || !names.isEmpty();
        }
    }

    private static void inspect(AccessibilityNodeInfo n, RowInfo ri, Rect tmp, int depth) {
        if (n == null || depth > 25) return;
        String id = shortId(n);
        CharSequence t = n.getText();
        boolean isQuoteTitle = false;
        if (id != null) {
            if (id.contains("quoted_title") || id.contains("quoted_author")) {
                ri.quoteTitles.add(n);
                isQuoteTitle = true;
            } else if (id.contains("name_in_group")) {   // name_in_group_tv, pushname_in_group_tv…
                CharSequence nm = textOf(n);
                if (nm != null && nm.length() > 0) ri.names.add(nm);
            } else if (id.equals("date")) {
                ri.date = true;
            } else if (id.equals("status") || id.equals("message_status")) {
                ri.status = true;                       // los ticks: solo en mensajes propios
            } else if (id.equals("message_text")) {
                ri.msgText = true;
            }
        }
        if (!ri.status && t == null) {
            // Por si WhatsApp cambia el id de los ticks: su descripción dice Leído/Entregado/Enviado…
            CharSequence d = n.getContentDescription();
            CharSequence cls = n.getClassName();
            if (d != null && cls != null && cls.toString().endsWith("ImageView")) {
                String s = Store.norm(d);
                if (TICKS.matcher(s).matches()) ri.status = true;
            }
        }
        if (t != null && t.length() > 0) {
            if (ri.key.length() < 400) ri.key.append(t).append('|');
            if (!isQuoteTitle) {
                n.getBoundsInScreen(tmp);
                if (tmp.width() > 0 && tmp.left < ri.contentLeft) ri.contentLeft = tmp.left;
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) inspect(n.getChild(i), ri, tmp, depth + 1);
    }

    private void scanList(AccessibilityNodeInfo list, String title, List<OverlayView.Box> out, int screenW) {
        Rect lb = new Rect();
        list.getBoundsInScreen(lb);
        if (lb.isEmpty()) return;

        List<AccessibilityNodeInfo> rows = new ArrayList<>();
        List<Rect> bounds = new ArrayList<>();
        for (int i = 0; i < list.getChildCount(); i++) {
            AccessibilityNodeInfo c = list.getChild(i);
            if (c == null) continue;
            Rect b = new Rect();
            c.getBoundsInScreen(b);
            if (b.isEmpty()) continue;
            int pos = 0;
            while (pos < bounds.size() && bounds.get(pos).top <= b.top) pos++;
            rows.add(pos, c);
            bounds.add(pos, b);
        }

        Rect tmp = new Rect();
        List<RowInfo> infos = new ArrayList<>();
        boolean hasNames = false;
        for (AccessibilityNodeInfo row : rows) {
            RowInfo ri = new RowInfo();
            inspect(row, ri, tmp, 0);
            infos.add(ri);
            if (!ri.names.isEmpty()) hasNames = true;
        }

        // Solo los grupos llevan nombre encima de los mensajes. En un chat individual no se
        // tapa nada "por si acaso" (si no, se taparía la conversación entera).
        String tkey = title == null ? null : Store.norm(title);
        if (hasNames && tkey != null) FilterService.addGroup(this, tkey);
        boolean isGroup = hasNames || (tkey != null && FilterService.GROUP_TITLES.contains(tkey));
        if (!isGroup) return;

        int prevState = ST_UNKNOWN;
        boolean prevIncoming = false;

        for (int i = 0; i < rows.size(); i++) {
            RowInfo ri = infos.get(i);
            if (!ri.isMessage()) continue;           // separadores, avisos del sistema, etc.

            boolean outgoing = ri.status
                    || (ri.names.isEmpty() && ri.contentLeft != Integer.MAX_VALUE
                    && ri.contentLeft > screenW * 0.35f);

            int state;
            if (!ri.names.isEmpty()) {
                boolean b = false;
                for (CharSequence nm : ri.names) {
                    if (Store.matches(nm, blocked)) b = true;
                    remember(nm);
                }
                state = b ? ST_BLOCKED : ST_OK;
            } else if (outgoing) {
                state = ST_OK;
            } else if (prevIncoming && prevState != ST_UNKNOWN) {
                state = prevState;                    // sigue la tanda del de arriba
            } else {
                Integer c = cache.get(ri.key.toString());
                state = c != null ? c : ST_UNKNOWN;
            }

            String key = ri.key.toString();
            if (state != ST_UNKNOWN && key.length() > 0) cache.put(key, state);

            Rect r = new Rect(bounds.get(i));
            if (r.intersect(lb)) {
                if (state == ST_BLOCKED) {
                    out.add(new OverlayView.Box(r, OverlayView.BLOCK));
                } else if (state == ST_UNKNOWN && !outgoing) {
                    out.add(new OverlayView.Box(r, hideDoubt ? OverlayView.DOUBT : OverlayView.UNKNOWN));
                } else if (diag && !outgoing) {
                    out.add(new OverlayView.Box(r, OverlayView.OK));
                }

                // Respuestas de otros que citan un mensaje del bloqueado.
                if (hideQuotes && state != ST_BLOCKED) {
                    for (AccessibilityNodeInfo q : ri.quoteTitles) {
                        if (Store.matches(textOf(q), blocked)) {
                            Rect qr = quoteBounds(q, bounds.get(i));
                            if (qr.intersect(lb)) out.add(new OverlayView.Box(qr, OverlayView.QUOTE));
                        }
                    }
                }
            }

            prevIncoming = !outgoing;
            prevState = outgoing ? ST_OK : state;
        }
    }

    /** Sube desde el autor de la cita hasta el recuadro de la cita, sin llegar a la fila entera. */
    private static Rect quoteBounds(AccessibilityNodeInfo title, Rect row) {
        AccessibilityNodeInfo best = title.getParent();
        AccessibilityNodeInfo p = best;
        Rect b = new Rect();
        for (int i = 0; i < 4 && p != null; i++) {
            p.getBoundsInScreen(b);
            if (b.height() >= row.height() * 0.9f) break;
            String id = shortId(p);
            if (id != null && id.contains("quote")) best = p;
            p = p.getParent();
        }
        Rect r = new Rect();
        (best != null ? best : title).getBoundsInScreen(r);
        if (r.height() >= row.height() * 0.9f) title.getBoundsInScreen(r);
        return r;
    }

    /** Lista de chats: "Pepe: mensaje" en la vista previa de un grupo. */
    private void scanPreviews(AccessibilityNodeInfo n, List<OverlayView.Box> out, int depth) {
        if (n == null || depth > 40) return;
        CharSequence t = n.getText();
        if (t != null && t.length() > 1) {
            String s = t.toString();
            int i = s.indexOf(':');
            boolean hit = (i > 0 && i <= 60 && Store.matches(s.substring(0, i), blocked))
                    || Store.matches(s.replace(":", ""), blocked) && isSenderView(n);
            if (hit) {
                Rect r = previewLine(n);
                if (!r.isEmpty()) out.add(new OverlayView.Box(r, OverlayView.PREVIEW));
                return;
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) scanPreviews(n.getChild(i), out, depth + 1);
    }

    /** El nombre suelto solo cuenta si está en la línea de la vista previa, no como título del chat. */
    private static boolean isSenderView(AccessibilityNodeInfo n) {
        String id = shortId(n);
        if (id != null && (id.contains("from") || id.contains("sender") || id.contains("author"))) return true;
        if (id != null && (id.contains("contact_name") || id.contains("conversations_row_contact"))) return false;
        // Sin id claro: el título del chat va arriba; si tiene texto encima en la misma fila, es la vista previa.
        AccessibilityNodeInfo p = n.getParent();
        if (p == null) return false;
        Rect nb = new Rect();
        n.getBoundsInScreen(nb);
        AccessibilityNodeInfo gp = p.getParent();
        AccessibilityNodeInfo box = gp != null ? gp : p;
        return hasTextAbove(box, nb, 0);
    }

    private static boolean hasTextAbove(AccessibilityNodeInfo n, Rect ref, int depth) {
        if (n == null || depth > 6) return false;
        CharSequence t = n.getText();
        if (t != null && t.length() > 0) {
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            if (b.bottom <= ref.top + 2 && b.bottom > ref.top - ref.height() * 3) return true;
        }
        for (int i = 0; i < n.getChildCount(); i++) if (hasTextAbove(n.getChild(i), ref, depth + 1)) return true;
        return false;
    }

    /**
     * Toda la línea de la vista previa: el remitente y el texto del mensaje, que WhatsApp pone
     * en vistas separadas. Se deja fuera el contador de no leídos y los iconos de la derecha.
     */
    private Rect previewLine(AccessibilityNodeInfo sender) {
        Rect line = new Rect();
        sender.getBoundsInScreen(line);
        if (line.isEmpty()) return line;
        int top = line.top, bottom = line.bottom;
        int split = Math.round(getResources().getDisplayMetrics().widthPixels * 0.60f);

        // Contenedor de la fila del chat: sube hasta 3 niveles.
        AccessibilityNodeInfo row = sender;
        for (int i = 0; i < 3; i++) {
            AccessibilityNodeInfo p = row.getParent();
            if (p == null) break;
            row = p;
        }
        int[] limit = {Integer.MAX_VALUE};
        unionSameLine(row, line, top, bottom, split, limit, 0);
        if (limit[0] != Integer.MAX_VALUE) line.right = Math.max(line.left, Math.min(line.right, limit[0]));
        return line;
    }

    /**
     * Une todo lo que está en la misma línea y empieza en la parte izquierda (remitente + texto).
     * Lo que empieza a la derecha del todo (contador, silenciado, fijado) marca dónde parar.
     */
    private static void unionSameLine(AccessibilityNodeInfo n, Rect line, int top, int bottom, int split,
                                      int[] limit, int depth) {
        if (n == null || depth > 8) return;
        boolean hasText = n.getText() != null && n.getText().length() > 0;
        if (n.getChildCount() == 0 || hasText) {
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            int cy = b.centerY();
            if (!b.isEmpty() && cy >= top && cy <= bottom && b.height() < (bottom - top) * 2.5f) {
                if (b.left >= split) {
                    if (b.left - 4 < limit[0]) limit[0] = b.left - 4;
                } else if (b.left >= line.left - 4) {
                    line.union(b);
                }
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) unionSameLine(n.getChild(i), line, top, bottom, split, limit, depth + 1);
    }

    // ---------------------------------------------------------------- Meta AI / Muse

    /** Busca los botones redondos de Meta AI y Muse (iconos sin texto, pequeños). */
    private static void scanAiButtons(AccessibilityNodeInfo n, List<Rect> out, int screenW, int depth) {
        if (n == null || depth > 40) return;
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        String id = shortId(n);
        if ((t == null || t.length() == 0) && (d != null || id != null)) {
            String s = Store.norm((d != null ? d : "") + " " + (id != null ? id : ""));
            if (AI_BTN.matcher(s).find()) {
                Rect b = new Rect();
                n.getBoundsInScreen(b);
                if (!b.isEmpty() && b.width() < screenW * 0.35f && b.height() < screenW * 0.35f) {
                    int pad = Math.max(4, b.width() / 12);   // también la sombra del botón
                    b.inset(-pad, -pad);
                    out.add(b);
                    return;
                }
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) scanAiButtons(n.getChild(i), out, screenW, depth + 1);
    }

    /** Tapón redondo que además se traga los toques, para que el botón no se pueda pulsar. */
    private static final class BlockerView extends android.view.View {
        private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        BlockerView(android.content.Context c) {
            super(c);
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            int m = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
            boolean dark = m == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            p.setColor(dark ? android.graphics.Color.rgb(11, 20, 26) : android.graphics.Color.WHITE);
            c.drawOval(0, 0, getWidth(), getHeight(), p);
        }

        @Override
        @SuppressWarnings("ClickableViewAccessibility")
        public boolean onTouchEvent(android.view.MotionEvent e) {
            return true;
        }
    }

    private void setBlockers(List<Rect> rects) {
        if (wm == null) return;
        int[] loc = new int[2];
        if (overlay != null) overlay.getLocationOnScreen(loc);
        while (blockers.size() > rects.size()) {
            BlockerView v = blockers.remove(blockers.size() - 1);
            try {
                wm.removeView(v);
            } catch (Exception ignored) {
            }
        }
        for (int i = 0; i < rects.size(); i++) {
            Rect r = rects.get(i);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    r.width(), r.height(),
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
            lp.x = r.left - loc[0];
            lp.y = r.top - loc[1];
            if (Build.VERSION.SDK_INT >= 28) {
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            try {
                if (i < blockers.size()) {
                    BlockerView v = blockers.get(i);
                    WindowManager.LayoutParams old = (WindowManager.LayoutParams) v.getLayoutParams();
                    if (old == null || old.x != lp.x || old.y != lp.y || old.width != lp.width || old.height != lp.height) {
                        wm.updateViewLayout(v, lp);
                    }
                } else {
                    BlockerView v = new BlockerView(this);
                    wm.addView(v, lp);
                    blockers.add(v);
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void remember(CharSequence name) {
        String k = Store.norm(name);
        if (k.isEmpty() || seenNames.contains(k)) return;
        seenNames.add(k);
        Store.addRecent(this, name);
    }

    // ---------------------------------------------------------------- diagnóstico

    private void dump(List<AccessibilityNodeInfo> roots) {
        StringBuilder sb = new StringBuilder();
        sb.append("Silenciador - volcado de pantalla de WhatsApp\n");
        sb.append("Android ").append(Build.VERSION.RELEASE).append(" / ").append(Build.MODEL).append("\n\n");
        for (AccessibilityNodeInfo r : roots) dumpNode(r, sb, 0);
        if (sb.length() > 60000) sb.setLength(60000);
        try (FileOutputStream fo = new FileOutputStream(new File(getFilesDir(), Store.DUMP_FILE))) {
            fo.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    private static void dumpNode(AccessibilityNodeInfo n, StringBuilder sb, int depth) {
        if (n == null || depth > 30 || sb.length() > 60000) return;
        for (int i = 0; i < depth; i++) sb.append(' ');
        CharSequence cls = n.getClassName();
        String c = cls == null ? "?" : cls.toString();
        sb.append(c.substring(c.lastIndexOf('.') + 1));
        String id = shortId(n);
        if (id != null) sb.append(" #").append(id);
        CharSequence t = n.getText();
        if (t != null && t.length() > 0) {
            String s = t.toString().replace('\n', ' ');
            sb.append(" \"").append(s.length() > 50 ? s.substring(0, 50) + "…" : s).append('"');
        }
        CharSequence d = n.getContentDescription();
        if (d != null && d.length() > 0) {
            String s = d.toString().replace('\n', ' ');
            sb.append(" [").append(s.length() > 40 ? s.substring(0, 40) + "…" : s).append(']');
        }
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        sb.append(' ').append(b.toShortString()).append('\n');
        for (int i = 0; i < n.getChildCount(); i++) dumpNode(n.getChild(i), sb, depth + 1);
    }
}
