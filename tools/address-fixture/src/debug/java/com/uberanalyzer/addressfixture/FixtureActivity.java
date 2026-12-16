package com.uberanalyzer.addressfixture;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Synthetic controls only: no service, screen capture, real offers, or outbound actions. */
public final class FixtureActivity extends Activity {
    private LinearLayout rows;
    private TextView state;
    private CountDownTimer timer;
    private long generation = 1L;
    private boolean reversed;
    private boolean omitSemantics;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        LinearLayout body = column();
        int pad = (int)(16 * getResources().getDisplayMetrics().density);
        body.setPadding(pad, pad, pad, pad);
        scroll.addView(body);
        setContentView(scroll);
        body.addView(label("Simulação local: duas ofertas inventadas"));
        body.addView(label("inDrive real: identidade, recusa e interação NÃO VERIFICADAS."));
        body.addView(label("Nenhuma recusa externa. Sem rede, permissões ou dados de passageiros."));
        state = label("Pronto para testar.");
        body.addView(state);
        button(body, "Começar janela de 20 s (simulação)", this::start);
        button(body, "Trocar pela mesma aparência, com novo ID", () -> {
            generation++;
            invalidatePreview("Outra oferta sintética ocupou o mesmo lugar; janela cancelada.");
            renderRows();
        });
        button(body, "Reordenar os dois cartões", () -> {
            reversed = !reversed;
            invalidatePreview("Ordem mudou; janela cancelada.");
            renderRows();
        });
        button(body, "Alternar modo sem sinal semântico", () -> {
            omitSemantics = !omitSemantics;
            invalidatePreview(omitSemantics ? "Sinal semântico ausente: NÃO VERIFICADO." : "Sinal sintético restaurado.");
            renderRows();
        });
        rows = column();
        body.addView(rows);
        renderRows();
    }

    private void start() {
        cancelTimer();
        if (omitSemantics) {
            state.setText("NÃO VERIFICADO: sem sinal de oferta; nenhuma recusa.");
            return;
        }
        state.setText("Janela sintética: 20 s.");
        timer = new CountDownTimer(20_000L, 1_000L) {
            @Override public void onTick(long remainingMs) {
                state.setText("Janela sintética: " + ((remainingMs + 999L) / 1_000L) + " s.");
            }
            @Override public void onFinish() {
                timer = null;
                state.setText("Venceu: nenhuma recusa externa. inDrive real: NÃO VERIFICADO.");
            }
        }.start();
    }

    private void renderRows() {
        rows.removeAllViews();
        if (reversed) { card(false); card(true); }
        else { card(true); card(false); }
    }

    private void card(boolean target) {
        LinearLayout card = column();
        String id = target ? "fixture-a-" + generation : "fixture-b";
        if (!omitSemantics) {
            card.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    if (Build.VERSION.SDK_INT >= 33) info.setUniqueId(id);
                }
            });
        }
        card.addView(label("Embarque Sintético → Destino Sintético"));
        button(card, "Selecionar cartão (local)", () ->
            invalidatePreview("Seleção sintética detectada; janela cancelada."));
        if (!omitSemantics) {
            button(card, "Recusar (somente simulação)", () ->
                invalidatePreview("Botão sintético reconhecido; nenhuma recusa externa."));
        }
        rows.addView(card);
    }

    @Override protected void onPause() {
        invalidatePreview("Janela perdeu foco; janela de teste cancelada.");
        super.onPause();
    }

    private void invalidatePreview(String message) {
        cancelTimer();
        state.setText(message);
    }

    private void cancelTimer() {
        if (timer != null) timer.cancel();
        timer = null;
    }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private TextView label(String message) {
        TextView v = new TextView(this);
        v.setText(message);
        v.setTextSize(16f);
        return v;
    }

    private void button(LinearLayout parent, String title, Runnable clicked) {
        Button v = new Button(this);
        v.setAllCaps(false);
        v.setText(title);
        v.setOnClickListener(view -> clicked.run());
        parent.addView(v);
    }
}
