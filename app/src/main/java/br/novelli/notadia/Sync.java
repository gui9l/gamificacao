package br.novelli.notadia;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Coleta o uso e envia para a planilha (script do Google). */
public class Sync {

    public static final String PREFS = "cfg";

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean temAcessoAoUso(Context c) {
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            int modo = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), c.getPackageName());
            return modo == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    /** Roda no máximo uma vez por vez; devolve uma mensagem para mostrar na tela. */
    public static synchronized String enviar(Context c) {
        SharedPreferences p = prefs(c);
        String url = p.getString("url", "").trim();
        String token = p.getString("token", "").trim();
        String msg;
        try {
            if (url.isEmpty() || token.isEmpty()) {
                msg = "Falta preencher o link e o código.";
            } else if (!temAcessoAoUso(c)) {
                msg = "Falta liberar o acesso ao uso (passo 1).";
            } else {
                JSONArray dias = new Coletor(c).coletar(7);
                JSONObject corpo = new JSONObject();
                corpo.put("token", token);
                corpo.put("days", dias);
                JSONObject porta = new JSONObject();   // contadores de hoje da Porta (o PC mostra)
                porta.put("date", new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()));
                porta.put("exp", Cfg.contDia(c, "exp"));
                porta.put("sai", Cfg.contDia(c, "sai"));
                porta.put("ree", Cfg.contDia(c, "ree"));
                porta.put("espMax", Cfg.contDia(c, "espMax"));
                porta.put("card", Cfg.contDia(c, "card"));   // vezes que trocou o feed pelos cards na Porta
                porta.put("ligada", Cfg.portaLigada(c));
                corpo.put("porta", porta);
                String resp = postar(url, corpo.toString());
                if (resp.trim().startsWith("<")) {
                    msg = "A planilha devolveu uma página da web, não a resposta. Confira se a implantação está como \"Qualquer pessoa\" e se o link termina em /exec.";
                    p.edit().putString("ultimo", msg).apply();
                    return msg;
                }
                JSONObject r = new JSONObject(resp);
                if (r.optBoolean("ok")) {
                    try {
                        JSONObject plano = r.optJSONObject("plano");
                        if (plano != null) {
                            p.edit().putString("plano", plano.toString()).apply();
                            Porta.aplicarConfig(c);   // o PC pode ter ligado/desligado a Porta
                            Lembretes.aplicar(c);
                        }
                        if (dias.length() > 0) {
                            JSONObject hoje = dias.getJSONObject(dias.length() - 1);
                            int total = hoje.optInt("total", 0);
                            guardarHoje(p, hoje);
                            Avisos.checar(c, p.getInt("insMin", 0) + p.getInt("tikMin", 0), plano);
                        }
                    } catch (Exception ignorada) { }
                    msg = "Enviado às " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date())
                            + " (" + dias.length() + " dias).";
                } else {
                    msg = "A planilha recusou: " + r.optString("erro", resp);
                }
            }
        } catch (Exception e) {
            msg = "Erro: " + e.getClass().getSimpleName() + " " + e.getMessage();
        }
        p.edit().putString("ultimo", msg).putLong("ultimoTs", System.currentTimeMillis()).apply();
        return msg;
    }

    /** Só o plano (leve): a Porta pergunta a cada 3 min, para lembrete novo chegar logo. Devolve true se mudou. */
    static boolean buscarPlano(Context c) {
        try {
            SharedPreferences p = prefs(c);
            String url = p.getString("url", "").trim(), token = p.getString("token", "").trim();
            if (url.isEmpty() || token.isEmpty()) return false;
            HttpURLConnection g = (HttpURLConnection) new URL(url + (url.contains("?") ? "&" : "?") + "plano=1&token="
                    + java.net.URLEncoder.encode(token, "UTF-8")).openConnection();
            g.setConnectTimeout(20000);
            g.setReadTimeout(30000);
            String txt = ler(g);
            g.disconnect();
            if (!txt.trim().startsWith("{")) return false;   // planilha ainda sem a versão nova
            JSONObject plano = new JSONObject(txt).optJSONObject("plano");
            if (plano == null || plano.toString().equals(p.getString("plano", ""))) return false;
            p.edit().putString("plano", plano.toString()).apply();
            Porta.aplicarConfig(c);
            Lembretes.aplicar(c);
            return true;
        } catch (Throwable e) { return false; }
    }

    static int[] somar(JSONArray apps, String[] pacotes) {
        int min = 0, ab = 0;
        if (apps != null) for (int i = 0; i < apps.length(); i++) {
            JSONObject a = apps.optJSONObject(i);
            if (a == null) continue;
            for (String pk : pacotes) if (pk.equals(a.optString("pkg"))) { min += a.optInt("min"); ab += a.optInt("opens"); }
        }
        return new int[]{min, ab};
    }

    /** Guarda o resumo de hoje para a tela do app mostrar. */
    private static void guardarHoje(SharedPreferences p, JSONObject hoje) {
        JSONArray apps = hoje.optJSONArray("apps");
        int[] ins = somar(apps, new String[]{"com.instagram.android", "com.instagram.lite"});
        int[] tik = somar(apps, new String[]{"com.zhiliaoapp.musically", "com.ss.android.ugc.trill"});
        p.edit().putInt("totalHoje", hoje.optInt("total", 0))
                .putInt("insMin", ins[0]).putInt("insAb", ins[1])
                .putInt("tikMin", tik[0]).putInt("tikAb", tik[1])
                .putLong("resumoTs", System.currentTimeMillis()).apply();
    }

    private static String ler(HttpURLConnection c) throws Exception {
        InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) return "";
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }

    /** O Apps Script responde ao POST com um redirecionamento; seguimos à mão para ler o resultado. */
    static String postar(String url, String corpo) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
        OutputStream os = c.getOutputStream();
        os.write(corpo.getBytes("UTF-8"));
        os.close();
        int code = c.getResponseCode();
        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
            String loc = c.getHeaderField("Location");
            c.disconnect();
            HttpURLConnection g = (HttpURLConnection) new URL(loc).openConnection();
            g.setConnectTimeout(20000);
            g.setReadTimeout(30000);
            String txt = ler(g);
            g.disconnect();
            return txt;
        }
        String txt = ler(c);
        c.disconnect();
        return txt;
    }
}
