package br.novelli.notadia;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.widget.TimePicker;
import android.widget.Toast;

import java.util.Calendar;
import java.util.Locale;

/** "Escolher horário" do lembrete: um relógio para marcar quando lembrar de novo (hora já passada = amanhã). */
public class EscolherHora extends Activity {

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        final String id = getIntent().getStringExtra("id");
        if (id == null) { finish(); return; }
        Calendar sug = Calendar.getInstance();
        sug.add(Calendar.HOUR_OF_DAY, 1);
        sug.set(Calendar.MINUTE, 0);
        TimePickerDialog d = new TimePickerDialog(this, new TimePickerDialog.OnTimeSetListener() {
            @Override public void onTimeSet(TimePicker v, int h, int m) {
                Calendar c = Calendar.getInstance();
                c.set(Calendar.HOUR_OF_DAY, h);
                c.set(Calendar.MINUTE, m);
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                boolean amanha = c.getTimeInMillis() <= System.currentTimeMillis();
                if (amanha) c.add(Calendar.DAY_OF_MONTH, 1);
                Lembretes.adiarPara(EscolherHora.this, id, c.getTimeInMillis());
                Toast.makeText(EscolherHora.this, String.format(Locale.US, "Lembro %s às %02d:%02d", amanha ? "amanhã" : "hoje", h, m),
                        Toast.LENGTH_SHORT).show();
                finish();
            }
        }, sug.get(Calendar.HOUR_OF_DAY), sug.get(Calendar.MINUTE), true);
        String t = getIntent().getStringExtra("texto");
        d.setTitle(t != null && !t.isEmpty() ? t : "Lembrar de novo às…");
        d.setOnCancelListener(new DialogInterface.OnCancelListener() {
            @Override public void onCancel(DialogInterface di) { finish(); }
        });
        d.show();
    }
}
