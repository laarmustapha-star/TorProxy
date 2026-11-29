package com.example.proxyclient.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;

import com.example.proxyclient.R;
import com.example.proxyclient.data.AppSettings;
import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.data.SettingsRepository;
import com.example.proxyclient.databinding.ActivityMainBinding;
import com.example.proxyclient.service.ConnectionSnapshot;
import com.example.proxyclient.service.ConnectionState;
import com.example.proxyclient.util.AutoConnectCoordinator;
import com.example.proxyclient.util.NetworkUtils;
import com.example.proxyclient.util.SplitTunnelMode;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.InputStream;
import java.io.OutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class MainActivity extends AppCompatActivity implements
        StatusFragment.StatusActionListener,
        ProfileEditorFragment.ProfileEditorHost,
        OnboardingDialogFragment.Host,
        AppSettingsDialogFragment.Host {

    private static final String PREFS = "proxyclient_ui";
    private static final String KEY_BATTERY_PROMPT_SHOWN = "battery_prompt_shown";

    private ProxyPages pages;
    private ActivityMainBinding binding;
    private MainViewModel viewModel;
    private SettingsRepository settingsRepository;

    private List<String> pendingExportProfileIds = new ArrayList<>();
    private String pendingExportPassphrase = "";

    private String overlayResumeId;
    private int overlayPort;
    private final ActivityResultLauncher<Intent> vpnPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                String id = overlayResumeId;
                overlayResumeId = null;
                if (result.getResultCode() == RESULT_OK) {
                    if (id != null) viewModel.resumeSavedProfile(id, overlayPort);
                    else viewModel.requestConnect();
                }
            });

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                // no-op
            });

    private final ActivityResultLauncher<String> createDocumentLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/octet-stream"), uri -> {
                if (uri == null) {
                    pendingExportProfileIds = new ArrayList<>();
                    pendingExportPassphrase = "";
                    return;
                }
                exportToUri(uri);
            });

    private final ActivityResultLauncher<String[]> openDocumentLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    promptImportPassphrase(uri);
                }
            });

    @Override protected void onStart() {
        super.onStart();
        com.example.proxyclient.service.OutsideStop.activityVisibility(1);
        viewModel.refreshSavedOverlayPort();
    }

    @Override protected void onStop() {
        com.example.proxyclient.service.OutsideStop.activityVisibility(-1);
        super.onStop();
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        settingsRepository = new SettingsRepository(this);
        applySavedTheme();
        super.onCreate(savedInstanceState);
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        viewModel = new ViewModelProvider(this).get(MainViewModel.class);

        pages = new ProxyPages(this, binding, viewModel, savedInstanceState);
        openOutsideProfile(getIntent());
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (!pages.back()) { setEnabled(false); getOnBackPressedDispatcher().onBackPressed(); setEnabled(true); }
            }
        });
        requestNotificationPermissionIfNeeded();

        viewModel.getConnectionSnapshot().observe(this, snapshot -> {
            if (snapshot != null && snapshot.state == ConnectionState.CONNECTED) {
                maybePromptBatteryOptimisation();
            }

        });

        maybeShowOnboarding();
        AutoConnectCoordinator.maybeAutoConnect(this, "launch");
    }

    private void maybeShowOnboarding() {
        if (!settingsRepository.get().onboardingComplete) {
            new OnboardingDialogFragment().show(getSupportFragmentManager(), "onboarding");
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        pages.save(out);
    }
    void editorDone() { pages.editorDone(); }
    @Override
    public void onConnectPressed() {
        Intent prepareIntent = viewModel.getVpnPrepareIntent();
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent);
        } else {
            viewModel.requestConnect();
        }
    }

    @Override
    public void onDisconnectPressed() {
        viewModel.requestDisconnect();
    }

    @Override
    public void onDiagnosePressed() {
        new DiagnosticsDialogFragment().show(getSupportFragmentManager(), "diagnostics");
    }

    @Override
    public void onImportPressed() {
        openDocumentLauncher.launch(new String[]{"*/*"});
    }

    @Override
    public void onExportPressed() {
        viewModel.getProfilesForExport(new MainViewModel.OperationCallback<List<ProfileEntity>>() {
            @Override
            public void onSuccess(List<ProfileEntity> profiles) {
                if (profiles == null || profiles.isEmpty()) {
                    Toast.makeText(MainActivity.this, R.string.no_profiles_to_export, Toast.LENGTH_SHORT).show();
                    return;
                }
                showExportProfilePicker(profiles);
            }

            @Override
            public void onError(String message) {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }
        });
    }

    @Override
    public void onNewProfilePressed() {
        ConnectionSnapshot snapshot = viewModel.getConnectionSnapshot().getValue();
        if (snapshot != null && snapshot.state.isActive()) {
            Toast.makeText(this, R.string.locked_while_connected, Toast.LENGTH_SHORT).show();
            return;
        }
        viewModel.createNewDraft();
    }

    @Override
    public void onSettingsPressed() {
        showSettingsDialog();
    }

    @Override
    public void onSplitAppsPressed() {
        showAllowedAppsDialog();
    }

    @Override
    public void onOnboardingFinished() {
        Toast.makeText(this, R.string.onboarding_complete, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onSettingsApplied() {
        if(pages!=null)pages.refreshSettings();
        applySavedTheme();
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show();
        // AppCompat recreates only when the effective night mode changes.
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openOutsideProfile(intent);
    }

    private void openOutsideProfile(Intent intent) {
        if (intent == null) return;
        String id = com.example.proxyclient.service.OutsideStop.consumeResumeToken(
                intent.getStringExtra("outside_resume_token"));
        intent.removeExtra("outside_resume_token");
        if (pages != null && id != null && !id.isEmpty()) {
            pages.openOutsideProfile(id, 0);
        }
    }

    void resumeOutsideProfile(String id, int port) {
        Intent permission = viewModel.getVpnPrepareIntent();
        if (permission == null) viewModel.resumeSavedProfile(id, port);
        else {
            overlayResumeId = id;
            overlayPort = port;
            vpnPermissionLauncher.launch(permission);
        }
    }

    void showFloatingControl() {
        android.content.SharedPreferences prefs = getSharedPreferences(com.example.proxyclient.data.SettingsRepository.PREFS, 0);
        boolean enabled = prefs.getBoolean("outside_stop", false);
        boolean granted = android.provider.Settings.canDrawOverlays(this);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.floating_control_label)
                .setMessage(R.string.floating_control_help)
                .setNegativeButton(android.R.string.cancel, null);
        if (enabled) dialog.setNeutralButton(R.string.floating_control_disable, (d, w) -> {
            prefs.edit().putBoolean("outside_stop", false).apply();
            if (pages != null) pages.refreshSettings();
        });
        if (!enabled || !granted) dialog.setPositiveButton(granted ? R.string.floating_control_enable : R.string.floating_control_allow, (d, w) -> {
            prefs.edit().putBoolean("outside_stop", true).apply();
            if (pages != null) pages.refreshSettings();
            if (!granted) {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + getPackageName())));
                } catch (android.content.ActivityNotFoundException ex) {
                    Toast.makeText(this, R.string.overlay_permission_missing, Toast.LENGTH_SHORT).show();
                }
            }
        });
        dialog.show();
    }

    @Override protected void onResume() {
        super.onResume();
        if (pages != null) pages.refreshSettings();
    }

    private void showSettingsDialog() {
        new AppSettingsDialogFragment().show(getSupportFragmentManager(), "settings");
    }

    private void showExportProfilePicker(List<ProfileEntity> profiles) {
        String[] names = new String[profiles.size()];
        boolean[] checked = new boolean[profiles.size()];
        for (int i = 0; i < profiles.size(); i++) {
            names[i] = profiles.get(i).name;
            checked[i] = i == 0;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.export_select_profiles)
                .setMultiChoiceItems(names, checked, (dialog, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.next, (dialog, which) -> {
                    List<String> selectedIds = new ArrayList<>();
                    for (int i = 0; i < profiles.size(); i++) {
                        if (checked[i]) {
                            selectedIds.add(profiles.get(i).id);
                        }
                    }
                    if (selectedIds.isEmpty()) {
                        Toast.makeText(this, R.string.select_profiles_first, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    promptExportPassphrase(selectedIds);
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void promptExportPassphrase(List<String> selectedIds) {
        View dialogView = getLayoutInflater().inflate(R.layout.dialog_allowed_apps, null, false);
        ViewGroup root = (ViewGroup) dialogView;
        root.removeAllViews();

        TextInputLayout passLayout = new TextInputLayout(this);
        passLayout.setHint(getString(R.string.export_passphrase));
        EditText passInput = new EditText(this);
        passInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passLayout.addView(passInput);

        TextInputLayout confirmLayout = new TextInputLayout(this);
        confirmLayout.setHint(getString(R.string.confirm_passphrase));
        EditText confirmInput = new EditText(this);
        confirmInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        confirmLayout.addView(confirmInput);

        root.addView(passLayout);
        root.addView(confirmLayout);

        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.export_profiles)
                .setView(root)
                .setPositiveButton(R.string.choose_file, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String pass = valueOf(passInput);
            String confirm = valueOf(confirmInput);
            passLayout.setError(null);
            confirmLayout.setError(null);
            if (pass.length() < 8) {
                passLayout.setError(getString(R.string.passphrase_too_short));
                return;
            }
            if (!pass.equals(confirm)) {
                confirmLayout.setError(getString(R.string.passphrases_do_not_match));
                return;
            }
            pendingExportProfileIds = selectedIds;
            pendingExportPassphrase = pass;
            dialog.dismiss();
            createDocumentLauncher.launch("torproxy-profiles-v6.pproxy");
        }));
        dialog.show();
    }

    private void exportToUri(Uri uri) {
        try {
            OutputStream outputStream = getContentResolver().openOutputStream(uri, "w");
            if (outputStream == null) {
                Toast.makeText(this, R.string.export_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            viewModel.exportProfiles(pendingExportProfileIds, outputStream, pendingExportPassphrase, new MainViewModel.OperationCallback<Integer>() {
                @Override
                public void onSuccess(Integer count) {
                    Toast.makeText(MainActivity.this, getString(R.string.export_success_count, count), Toast.LENGTH_LONG).show();
                    pendingExportProfileIds = new ArrayList<>();
                    pendingExportPassphrase = "";
                }

                @Override
                public void onError(String message) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                    pendingExportProfileIds = new ArrayList<>();
                    pendingExportPassphrase = "";
                }
            });
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void promptImportPassphrase(Uri uri) {
        TextInputLayout passLayout = new TextInputLayout(this);
        passLayout.setHint(getString(R.string.import_passphrase));
        EditText passInput = new EditText(this);
        passInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        passLayout.addView(passInput);

        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.import_profiles)
                .setView(passLayout)
                .setPositiveButton(R.string.preview_import, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();

        dialog.setOnShowListener(d -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String passphrase = valueOf(passInput);
            passLayout.setError(null);
            if (passphrase.length() < 8) {
                passLayout.setError(getString(R.string.passphrase_too_short));
                return;
            }
            dialog.dismiss();
            previewImport(uri, passphrase);
        }));
        dialog.show();
    }

    private void previewImport(Uri uri, String passphrase) {
        try {
            InputStream inputStream = getContentResolver().openInputStream(uri);
            if (inputStream == null) {
                Toast.makeText(this, R.string.import_failed, Toast.LENGTH_SHORT).show();
                return;
            }
            viewModel.prepareImport(inputStream, passphrase, new MainViewModel.OperationCallback<MainViewModel.ImportPreview>() {
                @Override
                public void onSuccess(MainViewModel.ImportPreview preview) {
                    showImportPreviewDialog(preview);
                }

                @Override
                public void onError(String message) {
                    Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                }
            });
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showImportPreviewDialog(MainViewModel.ImportPreview preview) {
        String message = getString(R.string.import_preview_count, preview.count)
                + "\n\n"
                + MainViewModel.describeImportedNames(preview.names);

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.import_preview_title)
                .setMessage(message)
                .setPositiveButton(R.string.import_now, (dialog, which) ->
                        viewModel.commitPreparedImport(new MainViewModel.OperationCallback<Integer>() {
                            @Override
                            public void onSuccess(Integer count) {
                                Toast.makeText(MainActivity.this, getString(R.string.import_success_count, count), Toast.LENGTH_LONG).show();
                            }

                            @Override
                            public void onError(String message) {
                                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                            }
                        }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showAllowedAppsDialog() {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_allowed_apps, null, false);
        TextInputEditText searchInput = dialogView.findViewById(R.id.appSearchInput);
        TextView summary = dialogView.findViewById(R.id.appPickerSummary);
        ListView listView = dialogView.findViewById(R.id.appListView);
        View clearButton = dialogView.findViewById(R.id.clearSelectionButton);

        ProfileDraft draft = viewModel.getDraftLiveData().getValue();
        if (draft == null || !SplitTunnelMode.usesSelectedApps(draft.splitTunnelMode)) {
            Toast.makeText(this, R.string.select_split_mode_first, Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> selectedPackages = draft.allowedApps == null ? new ArrayList<>() : new ArrayList<>(draft.allowedApps);
        AllowedAppsAdapter adapter = new AllowedAppsAdapter(getLayoutInflater(), new ArrayList<>());
        androidx.appcompat.app.AppCompatDialog picker = new androidx.appcompat.app.AppCompatDialog(this);
        picker.supportRequestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        picker.setContentView(dialogView);
        View save = dialogView.findViewById(R.id.appPickerSave);
        save.setEnabled(false);
        clearButton.setEnabled(false);
        save.setOnClickListener(v -> {
            viewModel.updateAllowedApps(adapter.selectedPackages());
            picker.dismiss();
        });
        dialogView.findViewById(R.id.appPickerCancel).setOnClickListener(v -> picker.dismiss());
        listView.setAdapter(adapter);
        summary.setText(R.string.loading_apps);

        new Thread(() -> {
            List<AllowedAppEntry> entries = buildAllowedApps(selectedPackages);
            runOnUiThread(() -> {
                if (!picker.isShowing() || isFinishing() || isDestroyed()) return;
                adapter.setEntries(entries);
                adapter.applyFilter(searchInput.getText() == null ? "" : searchInput.getText().toString());
                save.setEnabled(true);
                clearButton.setEnabled(true);
                adapter.updateSummary(summary);
            });
        }).start();

        listView.setOnItemClickListener((parent, view, position, id) -> {
            adapter.toggle(position);
            adapter.updateSummary(summary);
        });

        clearButton.setOnClickListener(v -> {
            adapter.clearSelection();
            adapter.updateSummary(summary);
        });

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                adapter.applyFilter(s == null ? "" : s.toString());
                adapter.updateSummary(summary);
            }
        });

        picker.show();
        android.view.Window window = picker.getWindow();
        if (window != null) {
            window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT);
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
    }

    private List<AllowedAppEntry> buildAllowedApps(List<String> selectedPackages) {
        Set<String> selected = new HashSet<>(selectedPackages);
        PackageManager packageManager = getPackageManager();
        Intent launcherIntent = new Intent(Intent.ACTION_MAIN);
        launcherIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = packageManager.queryIntentActivities(launcherIntent, 0);
        Set<String> seenPackages = new HashSet<>();
        List<AllowedAppEntry> results = new ArrayList<>();
        for (ResolveInfo info : infos) {
            String packageName = info.activityInfo.packageName;
            if (getPackageName().equals(packageName) || !seenPackages.add(packageName)) {
                continue;
            }
            CharSequence label = info.loadLabel(packageManager);
            Drawable icon = info.loadIcon(packageManager);
            results.add(new AllowedAppEntry(
                    label == null ? packageName : label.toString(),
                    packageName,
                    icon,
                    selected.contains(packageName)
            ));
        }
        sortEntries(results);
        return results;
    }

    private void sortEntries(List<AllowedAppEntry> entries) {
        final Collator collator = Collator.getInstance(Locale.getDefault());
        Collections.sort(entries, (left, right) -> {
            if (left.selected != right.selected) {
                return left.selected ? -1 : 1;
            }
            return collator.compare(left.label, right.label);
        });
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void maybePromptBatteryOptimisation() {
        android.content.SharedPreferences preferences = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (preferences.getBoolean(KEY_BATTERY_PROMPT_SHOWN, false)) {
            return;
        }
        if (NetworkUtils.isIgnoringBatteryOptimizations(this)) {
            preferences.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.battery_prompt_title)
                .setMessage(R.string.battery_prompt_message)
                .setPositiveButton(R.string.open_settings, (dialog, which) -> {
                    preferences.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply();
                    startActivity(NetworkUtils.buildBatteryOptimisationIntent(this));
                })
                .setNegativeButton(android.R.string.cancel, (dialog, which) ->
                        preferences.edit().putBoolean(KEY_BATTERY_PROMPT_SHOWN, true).apply())
                .show();
    }

    private void applySavedTheme() {
        AppSettings settings = settingsRepository == null ? new SettingsRepository(this).get() : settingsRepository.get();
        if (settings.themeMode == AppSettings.THEME_DARK) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
        } else if (settings.themeMode == AppSettings.THEME_LIGHT) {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
        } else {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        }
    }

    private String valueOf(EditText editText) {
        return editText.getText() == null ? "" : editText.getText().toString().trim();
    }

    private static class AllowedAppEntry {
        final String label;
        final String packageName;
        final Drawable icon;
        boolean selected;

        AllowedAppEntry(String label, String packageName, Drawable icon, boolean selected) {
            this.label = label;
            this.packageName = packageName;
            this.icon = icon;
            this.selected = selected;
        }
    }

    private static class AllowedAppsAdapter extends BaseAdapter {
        private final LayoutInflater inflater;
        private List<AllowedAppEntry> allEntries;
        private List<AllowedAppEntry> visibleEntries;
        private String lastQuery = "";

        AllowedAppsAdapter(LayoutInflater inflater, List<AllowedAppEntry> entries) {
            this.inflater = inflater;
            this.allEntries = new ArrayList<>(entries);
            this.visibleEntries = new ArrayList<>(entries);
        }

        void setEntries(List<AllowedAppEntry> entries) {
            this.allEntries = new ArrayList<>(entries);
            this.visibleEntries = new ArrayList<>(entries);
            notifyDataSetChanged();
        }

        void toggle(int position) {
            if (position < 0 || position >= visibleEntries.size()) {
                return;
            }
            AllowedAppEntry entry = visibleEntries.get(position);
            entry.selected = !entry.selected;
            sort();
            applyFilter(lastQuery);
        }

        void clearSelection() {
            for (AllowedAppEntry entry : allEntries) {
                entry.selected = false;
            }
            sort();
            applyFilter(lastQuery);
        }

        List<String> selectedPackages() {
            ArrayList<String> results = new ArrayList<>();
            for (AllowedAppEntry entry : allEntries) {
                if (entry.selected) {
                    results.add(entry.packageName);
                }
            }
            return results;
        }

        void applyFilter(String query) {
            lastQuery = query == null ? "" : query.trim().toLowerCase(Locale.getDefault());
            visibleEntries = new ArrayList<>();
            for (AllowedAppEntry entry : allEntries) {
                if (lastQuery.isEmpty()
                        || entry.label.toLowerCase(Locale.getDefault()).contains(lastQuery)
                        || entry.packageName.toLowerCase(Locale.getDefault()).contains(lastQuery)) {
                    visibleEntries.add(entry);
                }
            }
            notifyDataSetChanged();
        }

        void updateSummary(TextView view) {
            int count = selectedPackages().size();
            CharSequence summaryText = count == 0
                    ? view.getContext().getString(R.string.no_split_apps_selected)
                    : view.getContext().getString(R.string.selected_apps_count, count);
            view.setText(summaryText);
        }

        private void sort() {
            final Collator collator = Collator.getInstance(Locale.getDefault());
            Collections.sort(allEntries, (left, right) -> {
                if (left.selected != right.selected) {
                    return left.selected ? -1 : 1;
                }
                return collator.compare(left.label, right.label);
            });
        }

        @Override
        public int getCount() {
            return visibleEntries.size();
        }

        @Override
        public Object getItem(int position) {
            return visibleEntries.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ViewHolder holder;
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_allowed_app, parent, false);
                holder = new ViewHolder();
                holder.icon = convertView.findViewById(R.id.appIcon);
                holder.label = convertView.findViewById(R.id.appLabel);
                holder.packageName = convertView.findViewById(R.id.appPackage);
                holder.checkBox = convertView.findViewById(R.id.appCheck);
                convertView.setTag(holder);
            } else {
                holder = (ViewHolder) convertView.getTag();
            }
            AllowedAppEntry entry = visibleEntries.get(position);
            holder.icon.setImageDrawable(entry.icon);
            holder.label.setText(entry.label);
            holder.packageName.setText(entry.packageName);
            holder.checkBox.setChecked(entry.selected);
            return convertView;
        }

        static class ViewHolder {
            ImageView icon;
            TextView label;
            TextView packageName;
            CheckBox checkBox;
        }
    }
}
