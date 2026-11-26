package com.jesusmzb.puentemouse;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

/** Pantalla principal: estado de la conexión y ajustes. La primera vez abre el asistente. */
public class MainActivity extends AppCompatActivity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { refresh(); h.postDelayed(this, 700); }
    };
    private ImageView statusIcon;
    private CircularProgressIndicator statusProgress;
    private TextView statusTitle, statusSub, pcValue, keyValue, nameValue;
    private Button statusAction, statusAction2;
    private MatrixView matrix;
    private TextView matrixWhere;
    private View matrixBox;
    private View tryField;
    private String lastScreenLogged = "";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (BuildConfig.DEBUG && b == null) applyDebugExtras(getIntent());
        if (BuildConfig.DEBUG && getIntent().getBooleanExtra("open_control", false)) startActivity(new Intent(this, ControlActivity.class));
        if (!Settings.onboarded(this)) {
            startActivity(new Intent(this, OnboardingActivity.class));
            finish();
            return;
        }
        setContentView(R.layout.activity_main);
        limitWidth();
        MaterialToolbar tb = findViewById(R.id.toolbar);
        tb.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == R.id.menu_privacy) {
                open(getString(R.string.privacy_url));
            } else if (id == R.id.menu_about) {
                about();
            }
            return true;
        });

        statusIcon = findViewById(R.id.statusIcon);
        statusProgress = findViewById(R.id.statusProgress);
        statusTitle = findViewById(R.id.statusTitle);
        statusSub = findViewById(R.id.statusSub);
        statusAction = findViewById(R.id.statusAction);
        statusAction2 = findViewById(R.id.statusAction2);
        matrix = findViewById(R.id.matrix);
        matrixWhere = findViewById(R.id.matrixWhere);
        matrixBox = findViewById(R.id.matrixBox);
        askNotificationsOnce();
        pcValue = findViewById(R.id.pcValue);
        keyValue = findViewById(R.id.keyValue);
        nameValue = findViewById(R.id.nameValue);
        tryField = findViewById(R.id.tryField);

        findViewById(R.id.rowPc).setOnClickListener(v -> step(OnboardingActivity.FIND));
        findViewById(R.id.rowKey).setOnClickListener(v -> step(OnboardingActivity.KEY));
        findViewById(R.id.rowName).setOnClickListener(v -> changeName());
        findViewById(R.id.rowWizard).setOnClickListener(v -> {
            Settings.prefs(this).edit().putBoolean(Settings.ONBOARDED, false).apply();
            startActivity(new Intent(this, OnboardingActivity.class));
            finish();
        });
        expandable(R.id.rowTips, R.id.tipsText, R.id.tipsChevron);
        expandable(R.id.rowTrouble, R.id.troubleText, R.id.troubleChevron);
        findViewById(R.id.controlFull).setOnClickListener(v -> startActivity(new Intent(this, ControlActivity.class)));
        findViewById(R.id.controlFloating).setOnClickListener(v -> {
            if (MwbService.toggleFloatingPad()) moveTaskToBack(true);   // el touchpad queda flotando sobre las apps
            else android.widget.Toast.makeText(this, R.string.control_not_connected, android.widget.Toast.LENGTH_LONG).show();
        });
        com.google.android.material.materialswitch.MaterialSwitch edge = findViewById(R.id.edgeSwitch);
        edge.setChecked(Settings.prefs(this).getBoolean(Settings.EDGE_SWITCH, true));
        edge.setOnCheckedChangeListener((b2, on) -> { Settings.prefs(this).edit().putBoolean(Settings.EDGE_SWITCH, on).apply(); MwbService.onControlEnded(); });
        setupLayoutPicker();
        setupSidePicker();
        if (BuildConfig.DEBUG) setupDebugLogging();
    }

    @Override protected void onResume() { super.onResume(); lastScreenLogged = ""; h.post(tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacks(tick); }

    private void limitWidth() {
        float d = getResources().getDisplayMetrics().density;
        int max = (int) (720 * d);
        if (getResources().getDisplayMetrics().widthPixels > max) {
            View c = findViewById(R.id.content);
            ViewGroup.LayoutParams lp = c.getLayoutParams();
            lp.width = max;
            c.setLayoutParams(lp);
        }
    }

    /** Fila plegable: al tocarla muestra u oculta el texto. */
    private void expandable(int row, int text, int chevron) {
        View r = findViewById(row), t = findViewById(text), c = findViewById(chevron);
        r.setOnClickListener(v -> {
            boolean show = t.getVisibility() != View.VISIBLE;
            t.setVisibility(show ? View.VISIBLE : View.GONE);
            c.setRotation(show ? 180 : 0);
            if (android.os.Build.VERSION.SDK_INT >= 30) r.setStateDescription(getString(show ? R.string.expanded : R.string.collapsed));
        });
        if (android.os.Build.VERSION.SDK_INT >= 30) r.setStateDescription(getString(R.string.collapsed));
    }

    private void step(int s) {
        startActivity(new Intent(this, OnboardingActivity.class).putExtra(OnboardingActivity.EXTRA_ONLY_STEP, s));
    }

    private void open(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
    }

    private void about() {
        String version = BuildConfig.VERSION_NAME;
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.mipmap.ic_launcher)
                .setTitle(R.string.about_title)
                .setMessage(getString(R.string.about_body, version) + "\n\n" + getString(R.string.about_author))
                .setPositiveButton(R.string.done, null)
                .setNeutralButton(R.string.about_source, (d, w) -> open(getString(R.string.source_url)))
                .show();
    }

    // ---------------------------------------------------------------- estado

    private void refresh() {
        boolean perm = OnboardingActivity.accessibilityEnabled(this) && Settings.consent(this);
        int st = MwbService.state;
        statusAction.setVisibility(View.GONE);
        statusAction2.setVisibility(View.GONE);
        statusProgress.setVisibility(View.GONE);
        statusIcon.setVisibility(View.VISIBLE);
        String pc = pcLabel();
        if (BootReceiver.isPaused(this)) {
            setStatus(R.drawable.ic_error, getString(R.string.home_status_paused), getString(R.string.home_status_paused_sub));
            action(R.string.home_action_reactivate, () -> {
                try { startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (Exception ignored) { }
            });
            action2(R.string.home_action_autostart, this::openAutostart);
        } else if (!perm) {
            setStatus(R.drawable.ic_error, getString(R.string.home_status_no_permission), getString(R.string.home_status_no_permission_sub));
            action(R.string.home_action_permission, () -> step(OnboardingActivity.PERMISSION));
        } else if (st == MwbClient.ST_CONNECTED && MwbService.controlled) {
            setStatus(R.drawable.ic_check, getString(R.string.home_status_controlling), getString(R.string.home_status_connected_sub));
        } else if (st == MwbClient.ST_CONNECTED) {
            setStatus(R.drawable.ic_check, getString(R.string.home_status_connected, pc), getString(R.string.home_status_connected_sub));
        } else if (st == MwbClient.ST_BAD_KEY) {
            setStatus(R.drawable.ic_error, getString(R.string.home_status_bad_key), getString(R.string.home_status_bad_key_sub));
            action(R.string.home_action_key, () -> step(OnboardingActivity.KEY));
        } else if (st == MwbClient.ST_CONNECTING) {
            statusIcon.setVisibility(View.GONE);
            statusProgress.setVisibility(View.VISIBLE);
            setStatus(0, getString(R.string.home_status_connecting), MwbService.status);
        } else {
            setStatus(R.drawable.ic_error, getString(R.string.home_status_offline), getString(R.string.home_status_offline_sub));
            action(R.string.home_action_find, () -> step(OnboardingActivity.FIND));
        }
        updateMatrix(st == MwbClient.ST_CONNECTED);
        String host = Settings.host(this);
        pcValue.setText(pc.equals(host) ? host : pc + " · " + host);
        keyValue.setText(Settings.securityKey(this).isEmpty() ? "—" : getString(R.string.home_key_set));
        nameValue.setText(Settings.deviceName(this));
        if (BuildConfig.DEBUG) logScreen();
    }

    private String pcLabel() {
        String n = MwbService.pcName;
        if (n == null || n.isEmpty()) n = Settings.prefs(this).getString(Settings.PC_NAME, "");
        return n == null || n.isEmpty() ? Settings.host(this) : n;
    }

    private void setStatus(int icon, String title, String sub) {
        if (icon != 0) statusIcon.setImageResource(icon);
        if (!title.contentEquals(statusTitle.getText())) statusTitle.setText(title);
        statusSub.setText(sub);
        statusSub.setVisibility(sub == null || sub.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void action2(int text, Runnable r) {
        statusAction2.setText(text);
        statusAction2.setOnClickListener(v -> r.run());
        statusAction2.setVisibility(View.VISIBLE);
    }

    /** Ajustes de la app (inicio automático según el fabricante) y, después, los de batería. */
    private void openAutostart() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null)));
        } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- equipos de Mouse Without Borders

    private String lastMatrixKey = "";

    private void updateMatrix(boolean connected) {
        android.content.SharedPreferences p = Settings.prefs(this);
        String me = Settings.deviceName(this);
        String pcName = pcLabel();
        String saved = p.getString(Settings.MATRIX, null);
        boolean oneRow = p.getBoolean(Settings.MATRIX_ONE_ROW, true);
        String[] m;
        char side = MwbService.instance != null ? MwbService.instance.currentSide() : 0;
        if (saved != null && saved.toUpperCase(java.util.Locale.ROOT).contains(me.toUpperCase(java.util.Locale.ROOT))) {
            m = saved.split("\\|", -1);
        } else if (side != 0) {
            // sin la matriz de PowerToys: se dibuja sólo el PC y el tablet según el lado conocido
            oneRow = side == 'L' || side == 'R';
            m = side == 'R' ? new String[] {pcName, me, "", ""} : side == 'L' ? new String[] {me, pcName, "", ""}
                    : side == 'D' ? new String[] {pcName, "", me, ""} : new String[] {me, "", pcName, ""};
        } else {
            matrixBox.setVisibility(View.GONE);
            return;
        }
        String key = String.join("|", m) + oneRow + side + pcName;
        if (!key.equals(lastMatrixKey)) {
            lastMatrixKey = key;
            matrix.set(m, oneRow, me, pcName);
            int where = side == 'R' ? R.string.where_right : side == 'L' ? R.string.where_left
                    : side == 'D' ? R.string.where_below : side == 'U' ? R.string.where_above : 0;
            matrixWhere.setText(where == 0 ? "" : getString(R.string.matrix_where, getString(where), pcName));
            matrixWhere.setVisibility(where == 0 ? View.GONE : View.VISIBLE);
        }
        matrixBox.setVisibility(matrix.hasData() ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------- permiso de notificaciones (Android 13+)

    private static final String ASKED_NOTIF = "asked_notifications";

    /** Una sola vez, explicado antes de pedirlo: sólo sirve para avisar si Android detiene la app. */
    private void askNotificationsOnce() {
        if (android.os.Build.VERSION.SDK_INT < 33 || BuildConfig.DEBUG) return;
        if (Settings.prefs(this).getBoolean(ASKED_NOTIF, false)) return;
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        Settings.prefs(this).edit().putBoolean(ASKED_NOTIF, true).apply();
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.notif_rationale_title)
                .setMessage(R.string.notif_rationale_body)
                .setNegativeButton(R.string.notif_rationale_no, null)
                .setPositiveButton(R.string.notif_rationale_yes, (d, w) ->
                        requestPermissions(new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 7))
                .show();
    }

    private void action(int text, Runnable r) {
        statusAction.setText(text);
        statusAction.setOnClickListener(v -> r.run());
        statusAction.setVisibility(View.VISIBLE);
    }

    // ---------------------------------------------------------------- ajustes

    private void changeName() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_text, null);
        TextInputLayout til = v.findViewById(R.id.til);
        TextInputEditText et = v.findViewById(R.id.input);
        til.setHint(R.string.key_name_title);
        til.setHelperText(getString(R.string.key_name_help));
        til.setCounterEnabled(true);
        til.setCounterMaxLength(15);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        et.setText(Settings.deviceName(this));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.key_name_title)
                .setView(v)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String n = Settings.sanitizeName(et.getText() == null ? "" : et.getText().toString());
                    Settings.prefs(this).edit().putString(Settings.NAME, n).apply();
                    MwbService s = MwbService.instance;
                    if (s != null) s.reconnect();
                    refresh();
                })
                .show();
    }

    private void setupLayoutPicker() {
        AutoCompleteTextView view = findViewById(R.id.layoutValue);
        String[] names = {getString(R.string.layout_latam), getString(R.string.layout_spain), getString(R.string.layout_us)};
        view.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
        String cur = Settings.layout(this);
        int idx = 0;
        for (int i = 0; i < KeyTranslator.LAYOUT_IDS.length; i++) if (KeyTranslator.LAYOUT_IDS[i].equals(cur)) idx = i;
        view.setText(names[idx], false);
        view.setOnItemClickListener((p, v, pos, id) -> {
            Settings.prefs(this).edit().putString(Settings.LAYOUT, KeyTranslator.LAYOUT_IDS[pos]).apply();
            MwbService s = MwbService.instance;
            if (s != null) s.applyLayout();
        });
    }

    /** Posición del tablet: A automática, o el borde del PC que lleva al tablet (R = a la derecha del PC…). */
    private void setupSidePicker() {
        AutoCompleteTextView view = findViewById(R.id.sideValue);
        String[] ids = {"A", "R", "L", "U", "D"};
        String[] names = {getString(R.string.side_auto), getString(R.string.side_pc_right), getString(R.string.side_pc_left),
                getString(R.string.side_pc_top), getString(R.string.side_pc_bottom)};
        view.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
        String cur = Settings.prefs(this).getString(Settings.SIDE, "A");
        int idx = 0;
        for (int i = 0; i < ids.length; i++) if (ids[i].equals(cur)) idx = i;
        view.setText(names[idx], false);
        view.setOnItemClickListener((p, v, pos, id) -> {
            Settings.prefs(this).edit().putString(Settings.SIDE, ids[pos]).apply();
            MwbService.onControlEnded();   // recoloca la franja del borde
        });
    }

    // ---------------------------------------------------------------- sólo para la prueba automática (debug)

    /** am start -n com.jesusmzb.puentemouse/.MainActivity --es host IP --es key CLAVE [--es name X] [--ei port N] [--es layout LATAM] */
    private void applyDebugExtras(Intent i) {
        if (i == null || i.getExtras() == null || !i.hasExtra("host")) return;
        android.content.SharedPreferences.Editor e = Settings.prefs(this).edit();
        e.putString(Settings.HOST, i.getStringExtra("host"));
        if (i.hasExtra("name")) e.putString(Settings.NAME, i.getStringExtra("name"));
        if (i.hasExtra("port")) e.putInt(Settings.PORT, i.getIntExtra("port", Mwb.DEFAULT_BASE_PORT));
        if (i.hasExtra("layout")) e.putString(Settings.LAYOUT, i.getStringExtra("layout"));
        e.putBoolean(Settings.ONBOARDED, true).putBoolean(Settings.CONSENT, true).apply();
        if (i.hasExtra("key")) Settings.setSecurityKey(this, i.getStringExtra("key"));
        i.replaceExtras(new Bundle());
        MwbService s = MwbService.instance;
        if (s != null) s.reconnect();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (BuildConfig.DEBUG) applyDebugExtras(intent);
        if (BuildConfig.DEBUG && intent.getBooleanExtra("open_control", false)) startActivity(new Intent(this, ControlActivity.class));
        setIntent(new Intent(intent).replaceExtras(new Bundle()));
    }

    private void setupDebugLogging() {
        ((TextView) tryField).addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b2, int n) { }
            @Override public void onTextChanged(CharSequence c, int a, int b2, int n) { }
            @Override public void afterTextChanged(Editable e) { Log.i("MwbTouch", "campo=[" + e + "]"); }
        });
        tryField.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or, ob) -> logField());
    }

    private void logScreen() {
        MwbService s = MwbService.instance;
        String scr = s != null ? s.screenInfo() : "";
        if (!scr.equals(lastScreenLogged)) {
            lastScreenLogged = scr;
            Log.i("MwbTouch", "pantalla=" + scr);
            logField();
        }
    }

    private void logField() {
        int[] xy = new int[2];
        tryField.getLocationOnScreen(xy);
        Log.i("MwbTouch", "campo_centro=" + (xy[0] + tryField.getWidth() / 2) + "," + (xy[1] + tryField.getHeight() / 2));
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent e) {
        if (BuildConfig.DEBUG) Log.i("MwbTouch", MotionEvent.actionToString(e.getActionMasked()) + " " + (int) e.getRawX() + "," + (int) e.getRawY());
        return super.dispatchTouchEvent(e);
    }
}
