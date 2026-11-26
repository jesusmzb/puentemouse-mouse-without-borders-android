package com.jesusmzb.puentemouse;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

/**
 * Asistente de primer inicio: bienvenida → preparar el PC → buscar el PC → clave → permiso de
 * accesibilidad (con divulgación destacada) → prueba con el mouse.
 * Con el extra EXTRA_ONLY_STEP muestra un único paso (para "Buscar PC" / "Cambiar clave" desde la pantalla principal).
 */
public class OnboardingActivity extends AppCompatActivity {
    static final String EXTRA_ONLY_STEP = "only_step";
    static final int WELCOME = 0, PC = 1, FIND = 2, KEY = 3, PERMISSION = 4, TEST = 5, COUNT = 6;

    private final Handler h = new Handler(Looper.getMainLooper());
    private FrameLayout content;
    private LinearLayoutProgress progress;
    private TextView stepLabel;
    private Button back, next;
    private int step;
    private int onlyStep = -1;
    private View page;

    // estado del asistente
    private final List<Discovery.Host> hosts = new ArrayList<>();
    private String selectedHost, selectedName;
    private Discovery discovery;
    private MwbClient checker;
    private boolean keyOk, checking;
    private long testStart;
    private boolean declined;

    /** Pequeño envoltorio para el indicador (por si cambia el componente). */
    private static final class LinearLayoutProgress {
        final LinearProgressIndicator v;
        LinearLayoutProgress(LinearProgressIndicator v) { this.v = v; }
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_onboarding);
        content = findViewById(R.id.content);
        progress = new LinearLayoutProgress(findViewById(R.id.progress));
        stepLabel = findViewById(R.id.stepLabel);
        back = findViewById(R.id.back);
        next = findViewById(R.id.next);
        limitWidth();

        selectedHost = Settings.host(this);
        selectedName = Settings.prefs(this).getString(Settings.PC_NAME, null);
        onlyStep = getIntent().getIntExtra(EXTRA_ONLY_STEP, -1);
        step = onlyStep >= 0 ? onlyStep : (b != null ? b.getInt("step", WELCOME) : WELCOME);
        if (b != null) {
            selectedHost = b.getString("host", selectedHost);
            selectedName = b.getString("hostName", selectedName);
            keyOk = b.getBoolean("keyOk", false);
        }

        back.setOnClickListener(v -> goBack());
        next.setOnClickListener(v -> onNext());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { goBack(); }
        });
        show(step);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("step", step);
        out.putString("host", selectedHost);
        out.putString("hostName", selectedName);
        out.putBoolean("keyOk", keyOk);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (step == PERMISSION) refreshPermission(true);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        h.removeCallbacksAndMessages(null);
        if (discovery != null) discovery.cancel();
        stopChecker();
    }

    /** En tablets el contenido no pasa de 640 dp de ancho, centrado. */
    private void limitWidth() {
        float d = getResources().getDisplayMetrics().density;
        int max = (int) (640 * d);
        int w = getResources().getDisplayMetrics().widthPixels;
        if (w > max) {
            ViewGroup.LayoutParams lp = content.getLayoutParams();
            lp.width = max;
            content.setLayoutParams(lp);
        }
    }

    // ---------------------------------------------------------------- navegación

    private void goBack() {
        if (onlyStep >= 0 || step == WELCOME) { finish(); return; }
        if (checking) stopChecker();
        show(step - 1);
    }

    private void onNext() {
        switch (step) {
            case KEY:
                if (!keyOk) { checkKey(); return; }
                break;
            case TEST:
                finishOnboarding();
                return;
            default:
                break;
        }
        if (onlyStep >= 0) {
            if (step == FIND) saveHostIfSingle();
            finish();
            return;
        }
        show(step + 1);
    }

    private void finishOnboarding() {
        Settings.prefs(this).edit().putBoolean(Settings.ONBOARDED, true).apply();
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }

    private void show(int s) {
        if (discovery != null) { discovery.cancel(); discovery = null; }
        h.removeCallbacksAndMessages(null);
        step = s;
        boolean single = onlyStep >= 0;
        progress.v.setVisibility(single ? View.GONE : View.VISIBLE);
        stepLabel.setVisibility(single || s == WELCOME ? View.GONE : View.VISIBLE);
        progress.v.setProgressCompat(s + 1, true);
        stepLabel.setText(getString(R.string.step_of, s + 1, COUNT));
        back.setVisibility(s == WELCOME && !single ? View.INVISIBLE : View.VISIBLE);
        back.setText(single ? R.string.cancel : R.string.back);
        next.setEnabled(true);

        int layout;
        switch (s) {
            case WELCOME: layout = R.layout.step_welcome; break;
            case PC: layout = R.layout.step_pc; break;
            case FIND: layout = R.layout.step_find; break;
            case KEY: layout = R.layout.step_key; break;
            case PERMISSION: layout = R.layout.step_permission; break;
            default: layout = R.layout.step_test; break;
        }
        content.removeAllViews();
        page = LayoutInflater.from(this).inflate(layout, content, false);
        content.addView(page);
        ((android.widget.ScrollView) findViewById(R.id.scroll)).scrollTo(0, 0);

        switch (s) {
            case WELCOME: next.setText(R.string.welcome_start); break;
            case PC: setupPc(); break;
            case FIND: setupFind(); break;
            case KEY: setupKey(); break;
            case PERMISSION: setupPermission(); break;
            default: setupTest(); break;
        }
        // lectores de pantalla: anunciar el nuevo paso
        page.post(() -> page.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED));
    }

    // ---------------------------------------------------------------- 2. preparar el PC

    private void setupPc() {
        next.setText(R.string.pc_ready);
        page.findViewById(R.id.openPowerToys).setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.powertoys_url))));
            } catch (Exception ignored) { }
        });
    }

    // ---------------------------------------------------------------- 3. buscar el PC

    private void setupFind() {
        next.setText(single() ? R.string.save : R.string.next);
        page.findViewById(R.id.searchAgain).setOnClickListener(v -> startDiscovery());
        page.findViewById(R.id.manual).setOnClickListener(v -> manualHost());
        RadioGroup group = page.findViewById(R.id.hosts);
        group.setOnCheckedChangeListener((g, id) -> {
            View rb = g.findViewById(id);
            if (rb != null && rb.getTag() instanceof Discovery.Host) {
                Discovery.Host host = (Discovery.Host) rb.getTag();
                selectedHost = host.ip;
                selectedName = host.name;
                next.setEnabled(true);
            }
        });
        renderHosts();
        startDiscovery();
    }

    private boolean single() { return onlyStep >= 0; }

    private void startDiscovery() {
        if (discovery != null) discovery.cancel();
        hosts.removeIf(x -> !x.ip.equals(selectedHost) || x.name == null);
        page.findViewById(R.id.searching).setVisibility(View.VISIBLE);
        page.findViewById(R.id.searchAgain).setEnabled(false);
        ((TextView) page.findViewById(R.id.resultTitle)).setText("");
        page.findViewById(R.id.resultHelp).setVisibility(View.GONE);
        final View stepPage = page;
        discovery = Discovery.start(this, Settings.port(this) + 1, new Discovery.Callback() {
            @Override public void onFound(Discovery.Host host) {
                h.post(() -> { if (page == stepPage) addHost(host); });
            }
            @Override public void onDone(List<Discovery.Host> all, boolean hadNetwork) {
                h.post(() -> { if (page == stepPage) discoveryDone(hadNetwork); });
            }
        });
    }

    private void addHost(Discovery.Host host) {
        for (Discovery.Host x : hosts) if (x.ip.equals(host.ip)) { x.name = host.name; renderHosts(); return; }
        hosts.add(host);
        if (hosts.size() == 1 && (selectedHost == null || selectedHost.isEmpty())) {
            selectedHost = host.ip;
            selectedName = host.name;
        }
        renderHosts();
    }

    private void discoveryDone(boolean hadNetwork) {
        page.findViewById(R.id.searching).setVisibility(View.GONE);
        page.findViewById(R.id.searchAgain).setEnabled(true);
        TextView help = page.findViewById(R.id.resultHelp);
        if (!hadNetwork) {
            ((TextView) page.findViewById(R.id.resultTitle)).setText(R.string.find_none);
            help.setText(R.string.find_no_wifi);
            help.setVisibility(View.VISIBLE);
        } else if (hosts.isEmpty()) {
            ((TextView) page.findViewById(R.id.resultTitle)).setText(R.string.find_none);
            help.setText(R.string.find_none_help);
            help.setVisibility(View.VISIBLE);
        }
        renderHosts();
    }

    private void renderHosts() {
        if (step != FIND) return;
        RadioGroup group = page.findViewById(R.id.hosts);
        group.setOnCheckedChangeListener(null);
        group.removeAllViews();
        boolean any = false;
        // el PC guardado/seleccionado aparece aunque la búsqueda no lo encuentre
        List<Discovery.Host> list = new ArrayList<>(hosts);
        boolean selectedListed = false;
        for (Discovery.Host x : list) if (x.ip.equals(selectedHost)) selectedListed = true;
        if (!selectedListed && selectedHost != null && !selectedHost.isEmpty()) list.add(0, new Discovery.Host(selectedHost, selectedName));
        for (Discovery.Host x : list) {
            MaterialRadioButton rb = new MaterialRadioButton(this);
            rb.setId(View.generateViewId());
            rb.setTag(x);
            rb.setText(x.label(this) + "\n" + x.ip);
            rb.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge);
            rb.setMinHeight((int) (64 * getResources().getDisplayMetrics().density));
            rb.setPadding(rb.getPaddingLeft() + 16, 8, 8, 8);
            group.addView(rb);
            if (x.ip.equals(selectedHost)) rb.setChecked(true);
            any = true;
        }
        if (any && hosts.size() > 0) ((TextView) page.findViewById(R.id.resultTitle)).setText(R.string.find_found);
        group.setOnCheckedChangeListener((g, id) -> {
            View rb = g.findViewById(id);
            if (rb != null && rb.getTag() instanceof Discovery.Host) {
                Discovery.Host host = (Discovery.Host) rb.getTag();
                selectedHost = host.ip;
                selectedName = host.name;
                next.setEnabled(true);
            }
        });
        next.setEnabled(selectedHost != null && !selectedHost.isEmpty());
    }

    private void manualHost() {
        View v = LayoutInflater.from(this).inflate(R.layout.dialog_text, null);
        TextInputLayout til = v.findViewById(R.id.til);
        TextInputEditText et = v.findViewById(R.id.input);
        til.setHint(R.string.find_manual_hint);
        til.setHelperText(getString(R.string.find_manual_help));
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (selectedHost != null) et.setText(selectedHost);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.find_manual_title)
                .setView(v)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String ip = et.getText() == null ? "" : et.getText().toString().trim();
                    if (ip.isEmpty()) return;
                    selectedHost = ip;
                    selectedName = null;
                    renderHosts();
                })
                .show();
        et.requestFocus();
    }

    private void saveHostIfSingle() {
        if (selectedHost == null || selectedHost.isEmpty()) return;
        Settings.prefs(this).edit()
                .putString(Settings.HOST, selectedHost)
                .putString(Settings.PC_NAME, selectedName == null ? "" : selectedName)
                .apply();
        MwbService s = MwbService.instance;
        if (s != null) s.reconnect();
    }

    // ---------------------------------------------------------------- 4. clave

    private void setupKey() {
        TextInputEditText key = page.findViewById(R.id.key);
        TextInputLayout til = page.findViewById(R.id.keyLayout);
        String saved = Settings.securityKey(this);
        if (!saved.isEmpty() && !keyOk) key.setText(saved);
        key.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b2, int n) { }
            @Override public void onTextChanged(CharSequence c, int a, int b2, int n) { }
            @Override public void afterTextChanged(Editable e) {
                keyOk = false;
                til.setError(null);
                page.findViewById(R.id.checkRow).setVisibility(View.GONE);
                next.setText(R.string.key_check);
                next.setEnabled(true);
            }
        });
        key.setOnEditorActionListener((v, actionId, ev) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) { checkKey(); return true; }
            return false;
        });
        page.findViewById(R.id.paste).setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData c = cm.getPrimaryClip();
            CharSequence t = c != null && c.getItemCount() > 0 ? c.getItemAt(0).coerceToText(this) : null;
            if (t == null || t.toString().trim().isEmpty()) {
                til.setError(getString(R.string.key_paste_empty));
                return;
            }
            key.setText(Settings.normalizeKey(t.toString()));
            key.setSelection(key.getText().length());
        });
        page.findViewById(R.id.changeName).setOnClickListener(v -> changeName());
        updateNameLabel();
        next.setText(keyOk ? (single() ? R.string.done : R.string.next) : R.string.key_check);
    }

    private void updateNameLabel() {
        ((TextView) page.findViewById(R.id.deviceName)).setText(getString(R.string.key_name_label, Settings.deviceName(this)));
    }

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
                    if (step == KEY) updateNameLabel();
                    keyOk = false;
                    if (step == KEY) next.setText(R.string.key_check);
                })
                .show();
    }

    private void checkKey() {
        if (checking) return;
        TextInputEditText keyField = page.findViewById(R.id.key);
        TextInputLayout til = page.findViewById(R.id.keyLayout);
        String key = Settings.normalizeKey(keyField.getText() == null ? "" : keyField.getText().toString());
        if (key.length() < 16) {
            til.setError(getString(R.string.key_too_short, key.length()));
            return;
        }
        til.setError(null);
        if (selectedHost == null || selectedHost.isEmpty()) { show(FIND); return; }
        String target = selectedName != null && !selectedName.isEmpty() ? selectedName : selectedHost;
        setCheck(0, getString(R.string.key_checking, target));
        checking = true;
        next.setEnabled(false);
        final View stepPage = page;
        final String host = selectedHost;
        checker = new MwbClient(this, host, Settings.port(this), key, Settings.deviceName(this), Settings.machineId(this),
                new CheckListener() {
                    @Override public void onState(int st, String text) {
                        if (st == MwbClient.ST_CONNECTING || st == MwbClient.ST_OFF) return;
                        MwbClient c = checker;
                        String pc = c != null ? c.pcName : "";
                        h.post(() -> {
                            if (!checking) return;
                            checking = false;
                            stopChecker();
                            if (page != stepPage) return;
                            next.setEnabled(true);
                            if (st == MwbClient.ST_CONNECTED) {
                                keyOk = true;
                                selectedName = pc;
                                Settings.setSecurityKey(OnboardingActivity.this, key);
                                Settings.prefs(OnboardingActivity.this).edit()
                                        .putString(Settings.HOST, host).putString(Settings.PC_NAME, pc).apply();
                                MwbService s = MwbService.instance;
                                if (s != null) s.reconnect();
                                setCheck(1, getString(R.string.key_ok, pc));
                                next.setText(single() ? R.string.done : R.string.next);
                                h.postDelayed(() -> { if (page == stepPage && keyOk) onNext(); }, 1200);
                            } else if (st == MwbClient.ST_BAD_KEY) {
                                setCheck(2, getString(R.string.key_bad));
                                next.setText(R.string.key_check);
                            } else {
                                setCheck(2, getString(R.string.key_unreachable, target));
                                next.setText(R.string.key_check);
                            }
                        });
                    }
                });
        checker.start();
    }

    /** 0 = comprobando, 1 = bien, 2 = error. */
    private void setCheck(int kind, String text) {
        page.findViewById(R.id.checkRow).setVisibility(View.VISIBLE);
        page.findViewById(R.id.checkProgress).setVisibility(kind == 0 ? View.VISIBLE : View.GONE);
        ImageView icon = page.findViewById(R.id.checkIcon);
        icon.setVisibility(kind == 0 ? View.GONE : View.VISIBLE);
        icon.setImageResource(kind == 1 ? R.drawable.ic_check : R.drawable.ic_error);
        ((TextView) page.findViewById(R.id.checkText)).setText(text);
    }

    private void stopChecker() {
        MwbClient c = checker;
        checker = null;
        checking = false;
        if (c != null) new Thread(c::stop, "mwb-check-stop").start();
    }

    /** Escucha sólo el estado de la conexión de prueba. */
    private abstract static class CheckListener implements MwbClient.Listener {
        @Override public void onMouse(Mwb.Packet p) { }
        @Override public void onKeyboard(int vk, int flags) { }
        @Override public void onHideMouse() { }
        @Override public void onMachineSwitched() { }
        @Override public void onClipboardText(String text) { }
    }

    // ---------------------------------------------------------------- 5. permiso de accesibilidad

    private void setupPermission() {
        page.findViewById(R.id.openSettings).setOnClickListener(v -> requestAccessibility());
        page.findViewById(R.id.readDisclosure).setOnClickListener(v -> showDisclosure(false));
        page.findViewById(R.id.openAppInfo).setOnClickListener(v -> {
            try {
                startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null)));
            } catch (Exception ignored) { }
        });
        refreshPermission(false);
    }

    static boolean accessibilityEnabled(Context c) {
        if (MwbService.instance != null) return true;
        String list = android.provider.Settings.Secure.getString(c.getContentResolver(),
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (list == null) return false;
        String me = c.getPackageName() + "/" + MwbService.class.getName();
        String meShort = c.getPackageName() + "/." + MwbService.class.getSimpleName();
        for (String s : list.split(":")) if (s.equalsIgnoreCase(me) || s.equalsIgnoreCase(meShort)) return true;
        return false;
    }

    private void refreshPermission(boolean autoAdvance) {
        if (step != PERMISSION) return;
        boolean on = accessibilityEnabled(this) && Settings.consent(this);
        TextView st = page.findViewById(R.id.permState);
        st.setText(on ? R.string.perm_on : R.string.perm_off);
        st.setCompoundDrawablesRelativeWithIntrinsicBounds(on ? R.drawable.ic_check : R.drawable.ic_error, 0, 0, 0);
        page.findViewById(R.id.openSettings).setVisibility(on ? View.GONE : View.VISIBLE);
        page.findViewById(R.id.permSteps).setVisibility(on ? View.GONE : View.VISIBLE);
        page.findViewById(R.id.declined).setVisibility(declined && !on ? View.VISIBLE : View.GONE);
        next.setEnabled(on);
        next.setText(single() ? R.string.done : R.string.next);
        if (on) {
            MwbService s = MwbService.instance;
            if (s != null && s.isIdle()) s.reconnect();
            if (autoAdvance) h.postDelayed(() -> { if (step == PERMISSION) onNext(); }, 700);
        }
    }

    private void requestAccessibility() {
        if (!Settings.consent(this)) { showDisclosure(true); return; }
        openAccessibilitySettings();
    }

    /** Divulgación destacada exigida por Google Play antes de pedir el permiso de accesibilidad. */
    private void showDisclosure(boolean thenOpen) {
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_info)
                .setTitle(R.string.disclosure_title)
                .setMessage(R.string.disclosure_body)
                .setCancelable(false)
                .setNegativeButton(R.string.disclosure_decline, (d, w) -> {
                    Settings.prefs(this).edit().putBoolean(Settings.CONSENT, false).apply();
                    declined = true;
                    refreshPermission(false);
                })
                .setPositiveButton(R.string.disclosure_accept, (d, w) -> {
                    Settings.prefs(this).edit().putBoolean(Settings.CONSENT, true).apply();
                    declined = false;
                    MwbService s = MwbService.instance;
                    if (s != null) s.reconnect();
                    if (thenOpen && !accessibilityEnabled(this)) openAccessibilitySettings();
                    else refreshPermission(true);
                })
                .show();
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY));
        } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- 6. prueba

    private void setupTest() {
        next.setText(R.string.test_finish);
        testStart = SystemClock.uptimeMillis();
        pollTest();
    }

    private void pollTest() {
        if (step != TEST) return;
        TextView body = page.findViewById(R.id.testBody);
        char side = MwbService.sideFromPc();
        String sideText = side == 'L' ? getString(R.string.side_left) : side == 'R' ? getString(R.string.side_right)
                : side == 'U' ? getString(R.string.side_top) : side == 'D' ? getString(R.string.side_bottom) : null;
        body.setText(sideText != null ? getString(R.string.test_body_side, sideText) : getString(R.string.test_body_any));

        TextView state = page.findViewById(R.id.testState);
        boolean ok = MwbService.controlledAt > testStart || MwbService.controlled;
        if (ok) {
            page.findViewById(R.id.testProgress).setVisibility(View.GONE);
            page.findViewById(R.id.testIcon).setVisibility(View.VISIBLE);
            state.setText(R.string.test_ok);
            return;
        }
        if (MwbService.state != MwbClient.ST_CONNECTED && MwbService.state != MwbClient.ST_CONNECTING) {
            state.setText(getString(R.string.test_not_connected, MwbService.status));
        } else {
            state.setText(R.string.test_waiting);
        }
        h.postDelayed(this::pollTest, 500);
    }
}
