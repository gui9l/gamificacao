package br.novelli.notadia;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * Lembretes com hora no celular (03/12, pedido dele): o PC manda no plano os lembretes com horário
 * ("avisos": [{id, t (ms), x (texto)}]); aqui cada um vira um alarme exato. Na hora, notificação com som e vibração
 * e três botões: "Deu certo", "Mais 10 min" e "Escolher horário". Sem resposta, toca de novo a cada 5 min até ele
 * dizer que deu certo. A escolha volta ao Jarvis pela caixa da planilha ("§lembrete feito|adiar …").
 */
public class Lembretes extends BroadcastReceiver {

    static final String DISPARAR = "br.novelli.notadia.LEM_DISPARAR";
    static final String FEITO = "br.novelli.notadia.LEM_FEITO";
    static final String ADIAR10 = "br.novelli.notadia.LEM_ADIAR10";
    static final String CANAL = "lembretes";
    static final long REPETE_MS = 5 * 60000L;

    // ------------------------------------------------------------------ o que o PC mandou
    static JSONArray avisos(Context c) {
        JSONArray a = Cfg.plano(c).optJSONArray("avisos");
        return a != null ? a : new JSONArray();
    }

    static JSONObject aviso(Context c, String id) {
        JSONArray a = avisos(c);
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && id.equals(o.optString("id"))) return o;
        }
        return null;
    }

    private static SharedPreferences p(Context c) { return Sync.prefs(c); }

    static boolean feitoAqui(Context c, String id) { return p(c).getStringSet("lemFeito", new HashSet<String>()).contains(id); }

    static long adiadoAqui(Context c, String id) { return p(c).getLong("lemAdiado_" + id, 0); }

    /** Plano novo chegou: agenda cada lembrete com hora e desfaz os que sumiram (feitos/tirados no PC). */
    static void aplicar(Context c) {
        try {
            JSONArray a = avisos(c);
            Set<String> agora = new HashSet<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id");
                if (id.isEmpty()) continue;
                agora.add(id);
                if (feitoAqui(c, id)) continue;
                long t = Math.max(o.optLong("t", 0), adiadoAqui(c, id));
                if (t <= 0) continue;
                agendar(c, id, Math.max(t, System.currentTimeMillis() + 2000));
            }
            Set<String> antes = new HashSet<>(p(c).getStringSet("lemIds", new HashSet<String>()));
            SharedPreferences.Editor ed = p(c).edit();
            for (String id : antes) {
                if (!agora.contains(id)) {
                    cancelar(c, id);
                    ed.remove("lemAdiado_" + id);
                }
            }
            Set<String> feitos = new HashSet<>(p(c).getStringSet("lemFeito", new HashSet<String>()));
            feitos.retainAll(agora);   // o PC já tirou da lista: não precisa mais lembrar que foi feito
            ed.putStringSet("lemIds", agora).putStringSet("lemFeito", feitos).apply();
        } catch (Throwable e) { }
    }

    // ------------------------------------------------------------------ alarmes
    private static PendingIntent disparo(Context c, String id) {
        Intent i = new Intent(c, Lembretes.class).setAction(DISPARAR).putExtra("id", id);
        return PendingIntent.getBroadcast(c, ("d" + id).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void agendar(Context c, String id, long quando) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = disparo(c, id);
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, pi);
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, quando, pi);
        }
    }

    static void cancelar(Context c, String id) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(disparo(c, id));
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(id.hashCode());
    }

    // ------------------------------------------------------------------ o que ele escolheu
    static void feito(Context c, String id) {
        Set<String> f = new HashSet<>(p(c).getStringSet("lemFeito", new HashSet<String>()));
        f.add(id);
        p(c).edit().putStringSet("lemFeito", f).remove("lemAdiado_" + id).apply();
        cancelar(c, id);
        avisarPc(c, "§lembrete feito " + id);
    }

    static void adiarPara(Context c, String id, long quando) {
        p(c).edit().putLong("lemAdiado_" + id, quando).apply();
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(id.hashCode());
        agendar(c, id, quando);
        avisarPc(c, "§lembrete adiar " + id + " " + quando);
    }

    /** Conta ao Jarvis pela caixa da planilha (em segundo plano; sem internet, o PC fica sabendo no próximo plano). */
    static void avisarPc(final Context c, final String texto) {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    SharedPreferences sp = Sync.prefs(c);
                    JSONObject corpo = new JSONObject();
                    corpo.put("token", sp.getString("token", "").trim());
                    corpo.put("msg", new JSONObject().put("id", "l" + System.currentTimeMillis()).put("texto", texto));
                    Sync.postar(sp.getString("url", "").trim(), corpo.toString());
                } catch (Throwable e) { }
            }
        }).start();
    }

    // ------------------------------------------------------------------ notificação
    private static void canal(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CANAL) != null) return;
        NotificationChannel ch = new NotificationChannel(CANAL, "Lembretes do Jarvis", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("Toca na hora do lembrete e repete até você dizer que deu certo");
        ch.enableVibration(true);
        ch.setVibrationPattern(new long[]{0, 400, 200, 400});
        ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        nm.createNotificationChannel(ch);
    }

    private static PendingIntent botao(Context c, String acao, String id) {
        Intent i = new Intent(c, Lembretes.class).setAction(acao).putExtra("id", id);
        return PendingIntent.getBroadcast(c, (acao + id).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void mostrar(Context c, String id, String texto) {
        canal(c);
        Intent esc = new Intent(c, EscolherHora.class).putExtra("id", id).putExtra("texto", texto)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        PendingIntent piEsc = PendingIntent.getActivity(c, ("e" + id).hashCode(), esc,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CANAL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("Lembrete")
                .setContentText(texto)
                .setStyle(new Notification.BigTextStyle().bigText(texto))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setAutoCancel(false)
                .setContentIntent(piEsc)
                .addAction(new Notification.Action.Builder(null, "Deu certo", botao(c, FEITO, id)).build())
                .addAction(new Notification.Action.Builder(null, "Mais 10 min", botao(c, ADIAR10, id)).build())
                .addAction(new Notification.Action.Builder(null, "Escolher horário", piEsc).build())
                .build();
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(id.hashCode(), n);
    }

    @Override public void onReceive(Context c, Intent i) {
        String id = i.getStringExtra("id");
        String acao = i.getAction();
        if (id == null || acao == null) return;
        if (FEITO.equals(acao)) { feito(c, id); return; }
        if (ADIAR10.equals(acao)) { adiarPara(c, id, System.currentTimeMillis() + 10 * 60000L); return; }
        if (DISPARAR.equals(acao)) {
            if (feitoAqui(c, id)) return;
            JSONObject o = aviso(c, id);
            if (o == null) return;   // o PC já tirou (feito por voz, no painel…)
            mostrar(c, id, o.optString("x", "Lembrete"));
            agendar(c, id, System.currentTimeMillis() + REPETE_MS);   // insiste até ele dizer que deu certo
        }
    }
}
