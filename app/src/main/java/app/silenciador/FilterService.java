package app.silenciador;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Person;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Vigila las notificaciones de WhatsApp. Si una notificación de grupo trae mensajes de un
 * bloqueado (aunque te mencione), se quita la de WhatsApp y se pone una copia sin esos
 * mensajes. Si todos los mensajes nuevos son del bloqueado, no queda nada.
 *
 * Ojo: el sonido de WhatsApp suena en el instante en que publica la notificación, antes de
 * que nadie pueda quitarla. Para que no suene NUNCA por un bloqueado, activa "Reemitir todos
 * los grupos" y pon en silencio las notificaciones de grupos de WhatsApp: así el único aviso
 * sonoro lo da esta app, y solo para mensajes de los demás.
 */
public class FilterService extends NotificationListenerService {

    static final String CH_ALERT = "grupos";
    static final String CH_QUIET = "grupos_silencio";

    private static FilterService inst;
    /** título normalizado del grupo -> id de nuestra notificación */
    private static final Map<String, Integer> BY_TITLE = new ConcurrentHashMap<>();
    /** títulos normalizados de chats que sabemos que son grupos */
    static final Set<String> GROUP_TITLES = ConcurrentHashMap.newKeySet();
    private static boolean groupsLoaded;

    /** clave de la notificación de WhatsApp -> hora del último mensaje por el que ya avisamos */
    private final Map<String, Long> lastAlert = new HashMap<>();

    // ---------------------------------------------------------------- grupos conocidos

    static synchronized void loadGroups(Context c) {
        if (groupsLoaded) return;
        groupsLoaded = true;
        GROUP_TITLES.addAll(Store.list(c, Store.K_GROUPS));
    }

    static synchronized void addGroup(Context c, String titleNorm) {
        loadGroups(c);
        if (titleNorm == null || titleNorm.isEmpty() || !GROUP_TITLES.add(titleNorm)) return;
        List<String> l = new ArrayList<>(GROUP_TITLES);
        while (l.size() > 300) l.remove(0);
        Store.saveList(c, Store.K_GROUPS, l);
    }

    /** Al abrir el grupo en WhatsApp se quita nuestra copia de su notificación. */
    static void clearTitle(String title) {
        FilterService s = inst;
        if (s == null || title == null) return;
        Integer id = BY_TITLE.remove(Store.norm(title));
        if (id != null) {
            NotificationManager nm = s.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(id);
        }
    }

    // ---------------------------------------------------------------- ciclo de vida

    @Override
    public void onListenerConnected() {
        inst = this;
        loadGroups(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel a = new NotificationChannel(CH_ALERT, "Grupos (con aviso)", NotificationManager.IMPORTANCE_HIGH);
        a.setDescription("Mensajes de grupos de WhatsApp sin los de las personas bloqueadas");
        NotificationChannel q = new NotificationChannel(CH_QUIET, "Grupos (sin sonido)", NotificationManager.IMPORTANCE_LOW);
        q.setDescription("Actualizaciones que no traen mensajes nuevos de otras personas");
        nm.createNotificationChannel(a);
        nm.createNotificationChannel(q);
        // Repasa lo que ya hubiera en la barra al conectarse.
        try {
            StatusBarNotification[] act = getActiveNotifications();
            if (act != null) for (StatusBarNotification s : act) onNotificationPosted(s);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onListenerDisconnected() {
        if (inst == this) inst = null;
    }

    @Override
    public void onDestroy() {
        if (inst == this) inst = null;
        super.onDestroy();
    }

    // ---------------------------------------------------------------- filtrado

    private static final class Msg {
        CharSequence text;
        long time;
        CharSequence sender;     // null = mensaje propio
        Person person;           // API 28+
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            handle(sbn);
        } catch (Throwable ignored) {
        }
    }

    private void handle(StatusBarNotification sbn) {
        if (!HiderService.isWa(sbn.getPackageName())) return;
        if (!Store.flag(this, Store.K_ENABLED)) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        Bundle ex = n.extras;
        if (ex == null) return;
        Parcelable[] arr = ex.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (arr == null || arr.length == 0) return;

        CharSequence convTitle = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
        boolean group = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) || convTitle != null;
        if (!group) return;
        CharSequence title = convTitle != null ? convTitle : ex.getCharSequence(Notification.EXTRA_TITLE);
        if (title != null) addGroup(this, Store.norm(title));

        List<String> blocked = Store.blockedNorm(this);
        boolean repostAll = Store.flag(this, Store.K_REPOST_ALL);
        if (blocked.isEmpty() && !repostAll) return;

        List<Msg> kept = new ArrayList<>();
        int removed = 0;
        for (Parcelable p : arr) {
            if (!(p instanceof Bundle)) continue;
            Bundle b = (Bundle) p;
            Msg m = new Msg();
            m.text = b.getCharSequence("text");
            m.time = b.getLong("time");
            m.sender = b.getCharSequence("sender");
            if (Build.VERSION.SDK_INT >= 28) {
                Object o = b.getParcelable("sender_person");
                if (o instanceof Person) {
                    m.person = (Person) o;
                    if (m.sender == null) m.sender = m.person.getName();
                }
            }
            if (m.text == null) continue;
            if (m.sender != null && Store.matches(m.sender, blocked)) {
                removed++;
            } else {
                kept.add(m);
                if (m.sender != null) Store.addRecent(this, m.sender);
            }
        }

        if (removed == 0 && !repostAll) return;      // nada que tocar: se queda la de WhatsApp

        cancelNotification(sbn.getKey());
        NotificationManager nm = getSystemService(NotificationManager.class);
        int id = sbn.getKey().hashCode();
        String tkey = Store.norm(title);

        if (kept.isEmpty()) {
            nm.cancel(id);
            BY_TITLE.remove(tkey);
            cleanSummaries();
            return;
        }

        // ¿Hay algún mensaje de otra persona más nuevo que el último por el que avisamos?
        long newest = 0;
        for (Msg m : kept) if (m.sender != null && m.time > newest) newest = m.time;
        Long last = lastAlert.get(sbn.getKey());
        boolean alert = newest > 0 && (last == null || newest > last);
        if (alert) lastAlert.put(sbn.getKey(), newest);

        Notification.Builder nb = new Notification.Builder(this, alert ? CH_ALERT : CH_QUIET)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFF25D366)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setContentIntent(n.contentIntent)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setWhen(newest > 0 ? newest : System.currentTimeMillis())
                .setGroup("silenciador_grupos");
        if (n.getLargeIcon() != null) nb.setLargeIcon(n.getLargeIcon());

        Notification.MessagingStyle st;
        if (Build.VERSION.SDK_INT >= 28) {
            st = new Notification.MessagingStyle(new Person.Builder().setName("Tú").build());
            st.setGroupConversation(true);
        } else {
            //noinspection deprecation
            st = new Notification.MessagingStyle("Tú");
        }
        st.setConversationTitle(title);
        for (Msg m : kept) {
            if (Build.VERSION.SDK_INT >= 28) {
                Person who = m.person;
                if (who == null && m.sender != null) who = new Person.Builder().setName(m.sender).build();
                st.addMessage(new Notification.MessagingStyle.Message(m.text, m.time, who));
            } else {
                //noinspection deprecation
                st.addMessage(m.text, m.time, m.sender);
            }
        }
        nb.setStyle(st);

        // Mismos botones que WhatsApp (Responder, Marcar como leído): siguen yendo a WhatsApp.
        if (n.actions != null) for (Notification.Action a : n.actions) nb.addAction(a);

        nm.notify(id, nb.build());
        if (!tkey.isEmpty()) BY_TITLE.put(tkey, id);
        cleanSummaries();
    }

    /** Si de WhatsApp ya solo queda la notificación resumen, se quita también. */
    private void cleanSummaries() {
        try {
            StatusBarNotification[] act = getActiveNotifications();
            if (act == null) return;
            List<String> summaries = new ArrayList<>();
            int normal = 0;
            for (StatusBarNotification s : act) {
                if (!HiderService.isWa(s.getPackageName())) continue;
                if ((s.getNotification().flags & Notification.FLAG_GROUP_SUMMARY) != 0) summaries.add(s.getKey());
                else normal++;
            }
            if (normal == 0) for (String k : summaries) cancelNotification(k);
        } catch (Exception ignored) {
        }
    }
}
