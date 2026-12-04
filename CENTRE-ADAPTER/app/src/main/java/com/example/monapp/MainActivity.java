package com.example.monapp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.CalendarContract.Calendars;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class MainActivity extends Activity {
    private static final int REQUEST_CALENDAR = 610;
    private static final int BACKGROUND = Color.rgb(24, 20, 23);
    private static final int PANEL = Color.rgb(45, 34, 40);
    private static final int LIGHT = Color.rgb(255, 235, 238);
    private static final int FADED = Color.rgb(218, 191, 195);
    private static final int PINK = Color.rgb(255, 199, 207);
    private boolean loading;
    private int viewGeneration;
    private final java.util.concurrent.ExecutorService previewWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    private record LocalCalendar(String id, String label) {}

    @Override public void onCreate(Bundle instance) {
        super.onCreate(instance);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    @Override public void onResume() {
        super.onResume();
        if (!hasPermission() && AgendaCentreProvider.scope(this) != null) {
            // Clear the app-level selection when the UI observes revoked Android permission.
            AgendaCentreProvider.prefs(this).edit()
                    .remove(AgendaCentreProvider.SCOPED_IDS)
                    .remove(AgendaCentreProvider.DETAILS_CONSENT).apply();
        }
        render();
    }

    @Override public void onPause() {
        viewGeneration++;
        super.onPause();
    }

    @Override public void onDestroy() {
        previewWorker.shutdownNow();
        super.onDestroy();
    }

    private void render() {
        int generation = ++viewGeneration;
        Set<String> shared = AgendaCentreProvider.scope(this);
        boolean enabled = shared != null && !shared.isEmpty() && hasPermission();
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BACKGROUND);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(25), dp(26), dp(25), dp(20));
        scroll.addView(root);
        root.addView(label("LÉO · ESSAI LOCAL", 14, PINK, true), row(0, 7));
        root.addView(label("Agenda Android", 32, LIGHT, true), row(0, 7));
        root.addView(label("Aperçu pour le Centre de contrôle", 18, FADED, false), row(0, 20));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(17), dp(16), dp(17), dp(14));
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(PANEL);
        surface.setCornerRadius(dp(18));
        card.setBackground(surface);
        root.addView(card, row(0, 18));
        card.addView(label(enabled ? "Partage activé" : "Partage désactivé", 20, LIGHT, true), row(0, 6));
        String description = enabled
                ? "Source sélectionnée : " + shared.size() + " calendrier(s). Désactive la liaison ici quand tu veux."
                : "Choisis les calendriers à inclure. Rien n’est partagé tant que tu ne confirmes pas.";
        card.addView(label(description, 16, FADED, false), row(0, 10));
        if (enabled) {
            TextView preview = label("Vérification des événements du jour…", 16, LIGHT, false);
            card.addView(preview, row(0, 8));
            card.addView(button("Revérifier le compteur", this::render), row(0, 5));
            previewWorker.execute(() -> {
                Calendar now = Calendar.getInstance();
                Integer count;
                try {
                    count = AgendaCentreProvider.readCount(this, shared, now);
                } catch (RuntimeException ignored) {
                    count = null;
                }
                Integer result = count;
                runOnUiThread(() -> {
                    if (generation != viewGeneration || isFinishing() || isDestroyed()
                            || !hasPermission() || !shared.equals(AgendaCentreProvider.scope(this))) return;
                    Calendar current = Calendar.getInstance();
                    if (!current.getTimeZone().equals(now.getTimeZone())
                            || current.get(Calendar.YEAR) != now.get(Calendar.YEAR)
                            || current.get(Calendar.DAY_OF_YEAR) != now.get(Calendar.DAY_OF_YEAR)) {
                        preview.setText("La date a changé. Revérifie le compteur.");
                    } else if (result == null) {
                        preview.setText("Calendrier Android indisponible. Aucun nombre ne peut être confirmé.");
                    } else if (result == 0) {
                        preview.setText("Aucun événement aujourd’hui dans les calendriers choisis. Si Google Agenda en montre, vérifie que tu as coché le bon calendrier et que la synchronisation est active.");
                    } else {
                        preview.setText(result + (result == 1 ? " événement aujourd’hui." : " événements aujourd’hui.")
                                + " Si le nombre ne s’affiche pas dans le Centre, reviens à Aujourd’hui et touche Actualiser.");
                    }
                });
            });
        }
        card.addView(button(enabled ? "Modifier les calendriers choisis" : "Choisir les calendriers", this::requestChoice), row(0, 0));
        if (enabled) card.addView(button("Désactiver le partage", () -> {
            AgendaCentreProvider.prefs(this).edit()
                    .remove(AgendaCentreProvider.SCOPED_IDS)
                    .remove(AgendaCentreProvider.DETAILS_CONSENT).apply();
            render();
        }), row(6, 0));
        if (hasPermission()) card.addView(button("Gérer l’accès Android", this::appSettings), row(6, 0));

        if (enabled) {
            boolean details = AgendaCentreProvider.detailConsent(this) != null;
            root.addView(label(details ? "Titres et heures : autorisés" : "Titres et heures : désactivés",
                    19, LIGHT, true), row(0, 4));
            root.addView(label("Option distincte pour les événements du jour dans les calendriers choisis. Le Centre n’affiche ces détails qu’après déverrouillage.", 16, FADED, false), row(0, 7));
            root.addView(button(details ? "Revenir au compteur seulement" : "Autoriser les titres et heures",
                    () -> {
                        if (details) {
                            AgendaCentreProvider.prefs(this).edit().remove(AgendaCentreProvider.DETAILS_CONSENT).apply();
                            render();
                        } else {
                            requestDetails(shared);
                        }
                    }), row(0, 17));
        }
        root.addView(label("Par défaut, le Centre reçoit seulement le nombre d’événements du jour. Les lieux, comptes et notes ne sont jamais transmis.", 16, FADED, false), row(0, 13));
        root.addView(label("Agenda papier et les notes manuscrites restent dans leur application. Cet aperçu n’importe rien et ne remplace pas l’application qui fonctionne déjà.", 16, FADED, false), row(0, 0));
        setContentView(scroll);
    }

    private void requestDetails(Set<String> shared) {
        new AlertDialog.Builder(this)
                .setTitle("Autoriser les titres et heures?")
                .setMessage("Les titres peuvent contenir des renseignements privés. Le Centre pourra afficher le titre et l’heure des rendez-vous du jour provenant de tes calendriers choisis. Tu peux revenir au compteur seulement ici.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Autoriser", (dialog, which) -> {
                    if (!hasPermission() || !shared.equals(AgendaCentreProvider.scope(this))) return;
                    AgendaCentreProvider.prefs(this).edit()
                            .putString(AgendaCentreProvider.DETAILS_CONSENT, UUID.randomUUID().toString())
                            .apply();
                    render();
                })
                .show();
    }

    private void requestChoice() {
        if (hasPermission()) {
            loadChoices();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Choisir les calendriers")
                .setMessage("Android demande l’accès en lecture aux calendriers de ce profil. L’aperçu ne comptera que les événements des calendriers que tu coches ensuite. Rien ne peut être ajouté ou modifié.")
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Continuer", (dialog, which) -> requestPermissions(new String[]{Manifest.permission.READ_CALENDAR}, REQUEST_CALENDAR))
                .show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code != REQUEST_CALENDAR) return;
        if (hasPermission()) {
            render();
            loadChoices();
        } else if (grants.length > 0 && !shouldShowRequestPermissionRationale(Manifest.permission.READ_CALENDAR)) {
            new AlertDialog.Builder(this)
                    .setMessage("Aucun accès n’est accordé. Si tu changes d’idée, l’accès peut être activé dans les réglages Android.")
                    .setNegativeButton("Fermer", null).setPositiveButton("Réglages Android", (d, w) -> appSettings()).show();
        } else {
            Toast.makeText(this, "Accès refusé. Rien n’est partagé.", Toast.LENGTH_SHORT).show();
        }
    }

    private void loadChoices() {
        if (loading || !hasPermission()) return;
        loading = true;
        // The picker reads only display names/IDs of calendar containers, never event contents.
        new Thread(() -> {
            List<LocalCalendar> calendars = new ArrayList<>();
            try (Cursor cursor = getContentResolver().query(Calendars.CONTENT_URI,
                    new String[]{Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME},
                    Calendars.VISIBLE + " = ?", new String[]{"1"}, Calendars.CALENDAR_DISPLAY_NAME + " ASC")) {
                if (cursor != null) {
                    while (cursor.moveToNext()) {
                        if (cursor.isNull(0)) continue;
                        String label = cursor.getString(1);
                        calendars.add(new LocalCalendar(cursor.getString(0),
                                label == null || label.trim().isEmpty() ? "Calendrier sans nom" : label));
                    }
                }
            } catch (RuntimeException ignored) {
                calendars.clear();
            }
            runOnUiThread(() -> {
                loading = false;
                if (isFinishing() || isDestroyed() || !hasPermission()) return;
                if (calendars.isEmpty()) {
                    Toast.makeText(this, "Aucun calendrier visible dans ce profil Android.", Toast.LENGTH_LONG).show();
                } else {
                    showChoices(calendars);
                }
            });
        }, "local-calendar-picker").start();
    }

    private void showChoices(List<LocalCalendar> calendars) {
        Set<String> stored = AgendaCentreProvider.scope(this);
        Set<String> selection = new LinkedHashSet<>();
        String[] label = new String[calendars.size()];
        boolean[] checked = new boolean[calendars.size()];
        for (int i = 0; i < calendars.size(); i++) {
            LocalCalendar candidate = calendars.get(i);
            label[i] = candidate.label();
            checked[i] = stored != null && stored.contains(candidate.id());
            if (checked[i]) selection.add(candidate.id());
        }
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Calendriers à inclure")
                .setMultiChoiceItems(label, checked, (d, index, on) -> {
                    String id = calendars.get(index).id();
                    if (on) selection.add(id); else selection.remove(id);
                    ((AlertDialog)d).getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!selection.isEmpty() && selection.size() <= AgendaScope.LIMIT);
                })
                .setNegativeButton("Annuler", null)
                .setPositiveButton("Partager le nombre seulement", (d, w) -> {
                    Set<String> validated = AgendaScope.sanitize(selection);
                    if (hasPermission() && !validated.isEmpty()) {
                        AgendaCentreProvider.prefs(this).edit()
                                .putStringSet(AgendaCentreProvider.SCOPED_IDS, validated)
                                .remove(AgendaCentreProvider.DETAILS_CONSENT).apply();
                        render();
                    }
                }).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setEnabled(!selection.isEmpty() && selection.size() <= AgendaScope.LIMIT));
        dialog.show();
    }

    private boolean hasPermission() {
        return checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
    }
    private void appSettings() {
        Intent details = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
        if (details.resolveActivity(getPackageManager()) != null) startActivity(details);
    }
    private TextView label(String text, int sp, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(sp);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }
    private Button button(String text, Runnable callback) {
        Button choice = new Button(this);
        choice.setText(text);
        choice.setTextColor(PINK);
        choice.setTextSize(16);
        choice.setAllCaps(false);
        choice.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        choice.setOnClickListener(v -> callback.run());
        return choice;
    }
    private LinearLayout.LayoutParams row(int top, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(top);
        params.bottomMargin = dp(bottom);
        return params;
    }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
