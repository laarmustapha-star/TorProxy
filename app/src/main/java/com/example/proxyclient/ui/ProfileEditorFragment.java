package com.example.proxyclient.ui;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.proxyclient.R;
import com.example.proxyclient.BuildConfig;
import com.example.proxyclient.engine.ProxyType;
import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.databinding.FragmentProfileEditorBinding;
import com.example.proxyclient.service.ConnectionSnapshot;
import com.example.proxyclient.util.SplitTunnelMode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class ProfileEditorFragment extends Fragment {

    public interface ProfileEditorHost {
        void onImportPressed();
        void onExportPressed();
        void onNewProfilePressed();
        void onSettingsPressed();
        void onSplitAppsPressed();
    }

    private FragmentProfileEditorBinding binding;
    private MainViewModel viewModel;
    private boolean bindingDraft;
    private ProfileEditorHost host;
    private final List<ProfileEntity> profileOptions = new ArrayList<>();
    private boolean profilePickerOpen;
    @Nullable private String pendingSavedProfileLabel;

    public ProfileEditorFragment() {
        super(R.layout.fragment_profile_editor);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        binding = FragmentProfileEditorBinding.bind(view);
        viewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);

        if (requireActivity() instanceof ProfileEditorHost) {
            host = (ProfileEditorHost) requireActivity();
        }

        ((View) binding.settingsQuickButton.getParent()).setVisibility(View.GONE);
        bindDraft(viewModel.getDraftLiveData().getValue());
        setupListeners();
        binding.protocolMenu.setSimpleItems(new String[]{"HTTP", "HTTP + TLS", "SOCKS5", "SOCKS5 + TLS"});
        binding.protocolMenu.setOnItemClickListener((parent, item, position, id) -> {
            viewModel.enterEditMode();
            pushDraft();
        });
        binding.testProfileButton.setOnClickListener(v -> verifyVisibleDraft(true));
        binding.proxyCertificateInput.setOnClickListener(v -> openCertificateSheet());

        binding.savedProfilesInput.setThreshold(0);
        binding.advancedContent.setVisibility(View.GONE);

        binding.dnsSelector.setOnClickListener(v -> {
            if (!binding.dnsInput.isEnabled()) return;
            new com.google.android.material.dialog.MaterialAlertDialogBuilder(binding.getRoot().getContext())
                    .setTitle(R.string.proxy_dns_resolution)
                    .setItems(R.array.proxy_dns_choices, (dialog, which) -> {
                        if (binding == null) return;
                        if (which != 2) {
                            customDns = false;
                            String address = which == 0 ? "1.1.1.1" : which == 1 ? "8.8.8.8" : "proxy";
                            binding.dnsInput.setText(address);
                            renderDnsChoice(address);
                        }
                        else {
                            customDns = true;
                            renderDnsChoice(valueOf(binding.dnsInput));
                            if ("proxy".equals(valueOf(binding.dnsInput))) binding.dnsInput.setText("");
                            binding.dnsInput.requestFocus();
                            binding.dnsInput.selectAll();
                            androidx.core.view.WindowCompat.getInsetsController(requireActivity().getWindow(), binding.dnsInput)
                                    .show(androidx.core.view.WindowInsetsCompat.Type.ime());
                        }
                    }).show();
        });
        binding.advancedHeader.setOnClickListener(v -> toggleAdvanced());
        binding.saveProfileButton.setOnClickListener(v -> viewModel.saveCurrentDraft(() -> {
            hideTestResult();
            if (getActivity() instanceof MainActivity) ((MainActivity)getActivity()).editorDone();
        }));
        binding.deleteProfileButton.setOnClickListener(v -> requireActivity().getOnBackPressedDispatcher().onBackPressed());
        binding.newProfileButton.setOnClickListener(v -> {
            hideTestResult();
            if (host != null) {
                host.onNewProfilePressed();
            }
        });
        binding.settingsQuickButton.setOnClickListener(v -> {
            if (host != null) {
                host.onSettingsPressed();
            }
        });
        binding.importButton.setOnClickListener(v -> {
            if (host != null) {
                host.onImportPressed();
            }
        });
        binding.exportButton.setOnClickListener(v -> {
            if (host != null) {
                host.onExportPressed();
            }
        });
        binding.chooseAppsButton.setOnClickListener(v -> {
            viewModel.enterEditMode();
            if (host != null) {
                host.onSplitAppsPressed();
            }
        });
        viewModel.getProfiles().observe(getViewLifecycleOwner(), profiles -> {
            profileOptions.clear();
            if (profiles != null) {
                profileOptions.addAll(profiles);
            }
            List<String> names = new ArrayList<>();
            for (ProfileEntity entity : profileOptions) {
                names.add(entity.name);
            }
            ArrayAdapter<String> adapter = new ArrayAdapter<>(requireContext(),
                    android.R.layout.simple_dropdown_item_1line,
                    names);
            binding.savedProfilesInput.setAdapter(adapter);
        });

        viewModel.getDraftLiveData().observe(getViewLifecycleOwner(), draft -> { bindDraft(draft); scheduleVerification(); });
        viewModel.getEditorUiState().observe(getViewLifecycleOwner(), this::renderEditorUiState);
        viewModel.getValidationState().observe(getViewLifecycleOwner(), state -> {
            binding.profileNameLayout.setError(binding.profileNameInput.length() == 0 && binding.hostInput.length() == 0
                    ? null : state.profileNameError);
            binding.hostLayout.setError(binding.hostInput.length() == 0 ? null : state.hostError);
            binding.tlsServerNameLayout.setError(state.tlsServerNameError);
            binding.tlsFingerprintLayout.setError(state.tlsFingerprintError);
            binding.portLayout.setError(binding.portInput.length() == 0 ? null : state.portError);
            binding.usernameLayout.setError(state.usernameError);
            binding.passwordLayout.setError(state.passwordError);
            binding.dnsLayout.setError(state.dnsError);
            binding.udpRelayLayout.setError(state.udpRelayError);
            binding.splitAppsError.setText(state.splitAppsError == null ? "" : state.splitAppsError);
        });
        viewModel.getHttpWarningLiveData().observe(getViewLifecycleOwner(), warning -> {
            binding.httpModeWarning.setText(warning == null ? "" : warning);
            binding.httpModeWarning.setVisibility(!BuildConfig.DEBUG || warning == null || warning.isEmpty() ? View.GONE : View.VISIBLE);
        });
        viewModel.getConnectionSnapshot().observe(getViewLifecycleOwner(), this::renderConnectionState);
    }

    private void setupListeners() {
        TextWatcher watcher = new SimpleTextWatcher() {
            @Override
            public void afterTextChanged(Editable s) {
                pushDraft();
            }
        };

        binding.profileNameInput.addTextChangedListener(watcher);
        binding.hostInput.addTextChangedListener(watcher);
        binding.tlsServerNameInput.addTextChangedListener(watcher);
        binding.tlsFingerprintInput.addTextChangedListener(watcher);
        binding.portInput.addTextChangedListener(watcher);
        binding.usernameInput.addTextChangedListener(watcher);
        binding.passwordInput.addTextChangedListener(watcher);
        binding.dnsInput.addTextChangedListener(watcher);
        binding.udpRelayInput.addTextChangedListener(watcher);

        View.OnFocusChangeListener editFocusListener = (v, hasFocus) -> {
            if (hasFocus && !bindingDraft) {
                viewModel.enterEditMode();
            }
        };
        binding.profileNameInput.setOnFocusChangeListener(editFocusListener);
        binding.hostInput.setOnFocusChangeListener(editFocusListener);
        binding.portInput.setOnFocusChangeListener(editFocusListener);
        binding.usernameInput.setOnFocusChangeListener(editFocusListener);
        binding.passwordInput.setOnFocusChangeListener(editFocusListener);
        binding.dnsInput.setOnFocusChangeListener(editFocusListener);
        binding.udpRelayInput.setOnFocusChangeListener(editFocusListener);

        binding.authSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!bindingDraft) {
                viewModel.enterEditMode();
            }
            binding.authFieldsGroup.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            pushDraft();
        });
        binding.iproyalSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (bindingDraft) return;
            viewModel.enterEditMode();
            pushDraft();
        });
        binding.autoReconnectSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (!bindingDraft) {
                viewModel.enterEditMode();
            }
            pushDraft();
        });
        binding.proxyTypeGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (!bindingDraft) {
                viewModel.enterEditMode();
            }
            pushDraft();
        });
        binding.splitModeGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (!bindingDraft) {
                viewModel.enterEditMode();
            }
            pushDraft();
        });
        binding.savedProfilesInput.setOnItemClickListener((parent, view, position, id) -> {
            profilePickerOpen = false;
            pendingSavedProfileLabel = null;
            if (position >= 0 && position < profileOptions.size()) {
                hideTestResult();
                viewModel.loadProfile(profileOptions.get(position).id);
            } else {
                restoreSavedProfileFieldLabel();
            }
        });
        binding.savedProfilesInput.setOnClickListener(v -> openSavedProfilesPicker());
        binding.savedProfilesInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && !bindingDraft) {
                openSavedProfilesPicker();
            }
        });
        binding.savedProfilesInput.setOnDismissListener(() -> {
            if (profilePickerOpen) {
                profilePickerOpen = false;
                restoreSavedProfileFieldLabel();
            }
        });
    }

    private void bindDraft(ProfileDraft draft) {
        if (draft == null || binding == null) {
            return;
        }
        bindingDraft = true;
        String displayName = draft.name == null ? "" : draft.name;
        if (!Objects.equals(binding.savedProfilesInput.getText() == null ? "" : binding.savedProfilesInput.getText().toString(), displayName)) {
            binding.savedProfilesInput.setText(displayName, false);
        }
        pendingSavedProfileLabel = displayName;
        profilePickerOpen = false;
        updateField(binding.profileNameInput, draft.name);
        updateField(binding.hostInput, draft.host);
        updateField(binding.tlsServerNameInput, draft.tlsServerName);
        updateField(binding.tlsFingerprintInput, draft.tlsFingerprint);
        updateField(binding.portInput, draft.port);
        if (binding.authSwitch.isChecked() != draft.authEnabled) {
            binding.authSwitch.setChecked(draft.authEnabled);
        }
        binding.authFieldsGroup.setVisibility(draft.authEnabled ? View.VISIBLE : View.GONE);
        updateField(binding.usernameInput, draft.username);
        updateField(binding.passwordInput, draft.password);
        updateField(binding.dnsInput, draft.dnsResolver);
        renderDnsChoice(draft.dnsResolver);
        updateField(binding.udpRelayInput, draft.udpGatewayEndpoint);
        if (!binding.autoReconnectSwitch.isChecked()) {
            binding.autoReconnectSwitch.setChecked(true);
        }
        ProxyType protocol = ProxyType.fromRaw(draft.proxyType);
        binding.protocolMenu.setText(protocol.label, false);
        binding.testProfileButton.setVisibility(View.VISIBLE);
        binding.proxyCertificateLayout.setVisibility(protocol.tls ? View.VISIBLE : View.GONE);
        binding.tlsServerNameLayout.setVisibility(protocol.tls ? View.VISIBLE : View.GONE);
        binding.tlsFingerprintLayout.setVisibility(protocol.tls ? View.VISIBLE : View.GONE);
        binding.iproyalSwitch.setChecked(draft.forceIproyal);
        binding.iproyalSwitch.setVisibility(BuildConfig.DEBUG && !protocol.http && !protocol.tls ? View.VISIBLE : View.GONE);
        int expectedSplit = R.id.radioAllApps;
        if (SplitTunnelMode.INCLUDE_ONLY.equals(draft.splitTunnelMode)) {
            expectedSplit = R.id.radioIncludeApps;
        } else if (SplitTunnelMode.EXCLUDE_SELECTED.equals(draft.splitTunnelMode)) {
            expectedSplit = R.id.radioExcludeApps;
        }
        if (binding.splitModeGroup.getCheckedChipId() != expectedSplit) {
            binding.splitModeGroup.check(expectedSplit);
        }
        updateAllowedAppsSummary(draft);
        bindingDraft = false;
    }

    private void renderConnectionState(ConnectionSnapshot snapshot) {
        if (binding == null || snapshot == null) {
            return;
        }
        boolean locked = snapshot.state.isActive();
        binding.lockedBanner.setVisibility(locked ? View.VISIBLE : View.GONE);
        setEditorEnabled(!locked);
    }

    private void renderEditorUiState(MainViewModel.EditorUiState state) {
        if (binding == null || state == null) {
            return;
        }
        binding.profileActionRow.setVisibility(View.GONE);
        binding.saveProfileButton.setText(state.primaryTextRes);
        binding.deleteProfileButton.setContentDescription(getString(android.R.string.cancel));
        binding.saveProfileButton.setEnabled(state.primaryEnabled);
    }

    private void setEditorEnabled(boolean enabled) {
        binding.savedProfilesInput.setEnabled(enabled);
        binding.profileNameInput.setEnabled(enabled);
        binding.hostInput.setEnabled(enabled);
        binding.tlsServerNameInput.setEnabled(enabled);
        binding.tlsFingerprintInput.setEnabled(enabled);
        binding.portInput.setEnabled(enabled);
        binding.authSwitch.setEnabled(enabled);
        binding.iproyalSwitch.setEnabled(enabled);
        binding.usernameInput.setEnabled(enabled);
        binding.passwordInput.setEnabled(enabled);
        binding.dnsInput.setEnabled(enabled);
        binding.dnsSelector.setEnabled(enabled);
        binding.udpRelayInput.setEnabled(enabled);
        binding.autoReconnectSwitch.setEnabled(false);
        binding.radioSocks5.setEnabled(enabled);
        binding.radioHttp.setEnabled(enabled);
        binding.protocolMenu.setEnabled(enabled);
        binding.radioAllApps.setEnabled(enabled);
        binding.radioIncludeApps.setEnabled(enabled);
        binding.radioExcludeApps.setEnabled(enabled);
        binding.chooseAppsButton.setEnabled(enabled);
        binding.saveProfileButton.setEnabled(enabled && binding.saveProfileButton.isEnabled());
        binding.deleteProfileButton.setEnabled(enabled);
        binding.importButton.setEnabled(enabled);
        binding.exportButton.setEnabled(enabled);
        binding.newProfileButton.setEnabled(enabled);
        binding.advancedHeader.setEnabled(enabled);

    }

    private void pushDraft() {
        if (bindingDraft || binding == null) {
            return;
        }
        ProfileDraft draft = new ProfileDraft();
        ProfileDraft current = viewModel.getDraftLiveData().getValue();
        if (current != null) {
            draft.id = current.id;
            draft.createdAtEpochMs = current.createdAtEpochMs;
            draft.updatedAtEpochMs = current.updatedAtEpochMs;
            draft.allowedApps = new ArrayList<>(current.allowedApps == null ? new ArrayList<>() : current.allowedApps);
        }
        draft.name = valueOf(binding.profileNameInput);
        draft.host = valueOf(binding.hostInput);
        draft.tlsServerName = valueOf(binding.tlsServerNameInput);
        draft.tlsFingerprint = valueOf(binding.tlsFingerprintInput);
        draft.port = valueOf(binding.portInput);
        draft.authEnabled = binding.authSwitch.isChecked();
        draft.username = valueOf(binding.usernameInput);
        draft.password = valueOf(binding.passwordInput);
        draft.dnsResolver = valueOf(binding.dnsInput);
        draft.udpGatewayEndpoint = valueOf(binding.udpRelayInput);
        draft.autoReconnect = true;
        draft.proxyType = ProxyType.fromRaw(binding.protocolMenu.getText().toString()).label;
        draft.forceIproyal = "SOCKS5".equals(draft.proxyType) && binding.iproyalSwitch.isChecked();
        int splitId = binding.splitModeGroup.getCheckedChipId();
        draft.splitTunnelMode = splitId == R.id.radioIncludeApps ? SplitTunnelMode.INCLUDE_ONLY
                : splitId == R.id.radioExcludeApps ? SplitTunnelMode.EXCLUDE_SELECTED
                : SplitTunnelMode.ALL_APPS;
        if (!SplitTunnelMode.usesSelectedApps(draft.splitTunnelMode)) {
            draft.allowedApps.clear();
        }
        viewModel.updateDraft(draft);
        updateAllowedAppsSummary(draft);
        hideTestResult();
    }

    private void updateAllowedAppsSummary(ProfileDraft draft) {
        int count = draft == null || draft.allowedApps == null ? 0 : draft.allowedApps.size();
        if (!SplitTunnelMode.usesSelectedApps(draft == null ? null : draft.splitTunnelMode)) {
            binding.selectedAppsSummary.setText(R.string.use_all_apps);
            binding.chooseAppsButton.setText(R.string.choose_split_apps);
            return;
        }
        binding.selectedAppsSummary.setText(count == 0
                ? getString(R.string.no_split_apps_selected)
                : getString(R.string.selected_apps_count, count));
        binding.chooseAppsButton.setText(R.string.choose_split_apps);
    }

    private void openSavedProfilesPicker() {
        if (binding == null || bindingDraft) {
            return;
        }
        if (profileOptions.isEmpty()) {
            restoreSavedProfileFieldLabel();
            return;
        }
        ProfileDraft current = viewModel.getDraftLiveData().getValue();
        pendingSavedProfileLabel = current == null || current.name == null ? "" : current.name;
        profilePickerOpen = true;
        binding.savedProfilesInput.setText("", false);
        binding.savedProfilesInput.post(() -> {
            if (binding != null) {
                binding.savedProfilesInput.showDropDown();
            }
        });
    }

    private void restoreSavedProfileFieldLabel() {
        if (binding == null) {
            return;
        }
        String label = pendingSavedProfileLabel;
        if (label == null) {
            ProfileDraft current = viewModel.getDraftLiveData().getValue();
            label = current == null || current.name == null ? "" : current.name;
        }
        bindingDraft = true;
        binding.savedProfilesInput.setText(label, false);
        bindingDraft = false;
        pendingSavedProfileLabel = label;
    }

    private boolean customDns;
    private void renderDnsChoice(String address) {
        String value = address == null ? "" : address.trim();
        int choice = !customDns && "proxy".equals(value) ? 3 : customDns ? 2 : value.isEmpty() || "1.1.1.1".equals(value) ? 0
                : "8.8.8.8".equals(value) ? 1 : 2;
        binding.dnsSelector.setText(getResources().getStringArray(R.array.proxy_dns_choices)[choice]);
        binding.dnsLayout.setVisibility(choice == 2 ? View.VISIBLE : View.GONE);
    }

    private final android.os.Handler checkHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private long checkRevision;
    private boolean checking;
    private String verifiedCertificate;
    private final Runnable verifyDraft = this::verifyAutomatically;

    private void scheduleVerification() {
        if (certificateSheet != null) certificateSheet.dismiss();
        checkRevision++;
        checkHandler.removeCallbacks(verifyDraft);
        if (binding == null) return;
        verifiedCertificate = null;
        binding.proxyCertificateInput.setText(R.string.proxy_tls_certificate_pending);
        binding.proxyCertificateLayout.setError(null);
        binding.proxyCertificateLayout.setSuffixText(null);
        binding.usernameLayout.setSuffixText(null);
        binding.passwordLayout.setSuffixText(null);
        binding.hostLayout.setEndIconMode(com.google.android.material.textfield.TextInputLayout.END_ICON_NONE);
        binding.portLayout.setEndIconMode(com.google.android.material.textfield.TextInputLayout.END_ICON_NONE);
        checkHandler.postDelayed(verifyDraft, 900);
    }

    private void verifyAutomatically() {
        if (binding == null || !binding.getRoot().isShown()) return;
        ProxyType protocol = ProxyType.fromRaw(binding.protocolMenu.getText().toString());
        if (!protocol.tls) {
            verifyVisibleDraft(false);
            return;
        }
        if (com.example.proxyclient.util.Validators.validateOptionalTlsServerName(
                valueOf(binding.tlsServerNameInput)) != null) return;
        String port = valueOf(binding.portInput);
        if (valueOf(binding.hostInput).isEmpty() || !port.matches("[0-9]{1,5}")) return;
        int number = Integer.parseInt(port);
        if (number < 1 || number > 65535) return;
        long revision = checkRevision;
        viewModel.inspectProxyCertificate(new MainViewModel.OperationCallback<com.example.proxyclient.util.ProxyConnectionTester.Result>() {
            @Override public void onSuccess(com.example.proxyclient.util.ProxyConnectionTester.Result result) {
                if (binding == null || revision != checkRevision) return;
                if (result.available) {
                    showVerifiedCertificate(result.certificate);
                    verifyVisibleDraft(false);
                } else {
                    binding.proxyCertificateInput.setText(R.string.proxy_tls_certificate_unverified);
                    binding.proxyCertificateLayout.setError(connectionMessage(result.message));
                }
            }
            @Override public void onError(String message) {
                if (binding != null && revision == checkRevision) {
                    binding.proxyCertificateLayout.setError(connectionMessage(message));
                }
            }
        });
    }

    private com.google.android.material.bottomsheet.BottomSheetDialog certificateSheet;
    private boolean certificateReviewRunning;

    private void openCertificateSheet() {
        if (binding == null || !isResumed() || certificateSheet != null || certificateReviewRunning) return;
        int nightMode = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        int theme = nightMode == android.content.res.Configuration.UI_MODE_NIGHT_YES
                ? R.style.ProxyCertificateDark : R.style.ProxyCertificateLight;
        var context = new androidx.appcompat.view.ContextThemeWrapper(requireContext(), theme);
        var sheet = new com.google.android.material.bottomsheet.BottomSheetDialog(context);
        certificateSheet = sheet;
        sheet.setOnDismissListener(dialog -> {
            if (certificateSheet == sheet) certificateSheet = null;
        });
        if (verifiedCertificate != null) {
            renderCertificateSheet(sheet, verifiedCertificate, true, null);
            sheet.show();
            return;
        }
        certificateReviewRunning = true;
        long revision = checkRevision;
        renderCertificateSheet(sheet, null, false, getString(R.string.proxy_sheet_checking));
        sheet.show();
        viewModel.reviewProxyCertificate(new MainViewModel.OperationCallback<com.example.proxyclient.util.ProxyConnectionTester.Result>() {
            @Override public void onSuccess(com.example.proxyclient.util.ProxyConnectionTester.Result result) {
                finish(result.certificate, result.message);
            }
            @Override public void onError(String message) { finish(null, message); }
            private void finish(String details, String message) {
                certificateReviewRunning = false;
                if (binding == null || revision != checkRevision || certificateSheet != sheet
                        || !sheet.isShowing() || !isResumed()) return;
                renderCertificateSheet(sheet, details, false, details == null ? connectionMessage(message) : null);
            }
        });
    }

    private void renderCertificateSheet(
            com.google.android.material.bottomsheet.BottomSheetDialog sheet,
            String details, boolean verified, String message) {
        var context = sheet.getContext();
        var scroll = new android.widget.ScrollView(context);
        var content = new android.widget.LinearLayout(context);
        content.setOrientation(android.widget.LinearLayout.VERTICAL);
        float density = getResources().getDisplayMetrics().density;
        int inset = Math.round(24 * density);
        content.setPadding(inset, inset, inset, inset);
        scroll.addView(content);
        addCertificateText(content, getString(R.string.proxy_tls_certificate_label), 24, true);
        if (details == null) {
            addCertificateText(content, message, 16, false).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        } else {
            addCertificateText(content, getString(verified ? R.string.proxy_editor_certificate_verified
                    : R.string.proxy_tls_certificate_unverified), 16, true);
            addCertificateRow(content, R.string.proxy_sheet_server, certificateValue(details, "Issued to: "));
            addCertificateRow(content, R.string.proxy_sheet_issuer, certificateValue(details, "Issued by: "));
            addCertificateRow(content, R.string.proxy_sheet_expires, certificateValue(details, "Expires: "));
            var more = new com.google.android.material.button.MaterialButton(context);
            more.setText(R.string.proxy_sheet_details);
            var extra = new android.widget.LinearLayout(context);
            extra.setOrientation(android.widget.LinearLayout.VERTICAL);
            extra.setVisibility(View.GONE);
            String fingerprint = certificateValue(details, "SHA-256: ");
            addCertificateRow(extra, R.string.proxy_sheet_valid_from, certificateValue(details, "Valid from: "));
            if (fingerprint.matches("(?i)([0-9a-f]{2}:){31}[0-9a-f]{2}")) {
                addCertificateRow(extra, R.string.proxy_sheet_fingerprint, fingerprint);
                if (!verified) addCertificateText(extra, getString(R.string.proxy_sheet_compare), 14, false);
                var copy = new com.google.android.material.button.MaterialButton(context);
                copy.setText(R.string.proxy_sheet_copy);
                copy.setOnClickListener(v -> {
                    android.content.ClipboardManager clipboard =
                            context.getSystemService(android.content.ClipboardManager.class);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                                getString(R.string.proxy_sheet_fingerprint), fingerprint));
                        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context,
                                R.string.proxy_sheet_copied, Toast.LENGTH_SHORT).show();
                    }
                });
                extra.addView(copy);
            }
            more.setOnClickListener(v -> {
                boolean expand = extra.getVisibility() != View.VISIBLE;
                extra.setVisibility(expand ? View.VISIBLE : View.GONE);
                more.setText(expand ? R.string.proxy_sheet_hide_details : R.string.proxy_sheet_details);
            });
            content.addView(more);
            content.addView(extra);
        }
        var close = new com.google.android.material.button.MaterialButton(context);
        close.setText(R.string.proxy_sheet_done);
        close.setOnClickListener(v -> sheet.dismiss());
        content.addView(close);
        sheet.setContentView(scroll);
    }

    private void addCertificateRow(android.widget.LinearLayout parent, int label, String value) {
        if (value.isEmpty()) return;
        var caption = addCertificateText(parent, getString(label), 13, true);
        caption.setPadding(0, Math.round(12 * getResources().getDisplayMetrics().density), 0, 0);
        addCertificateText(parent, value, 16, false);
    }

    private android.widget.TextView addCertificateText(
            android.widget.LinearLayout parent, String value, int size, boolean bold) {
        var label = new androidx.appcompat.widget.AppCompatTextView(parent.getContext());
        label.setText(value);
        label.setTextSize(size);
        if (bold) label.setTypeface(label.getTypeface(), android.graphics.Typeface.BOLD);
        parent.addView(label);
        return label;
    }

    private static String certificateValue(String details, String prefix) {
        for (String line : details.split("\n")) {
            if (line.startsWith(prefix)) return line.substring(prefix.length());
        }
        return "";
    }

    @Override public void onDestroyView() {
        checkRevision++;
        checkHandler.removeCallbacks(verifyDraft);
        if (certificateSheet != null) certificateSheet.dismiss();
        certificateSheet = null;
        binding = null;
        super.onDestroyView();
    }

    private void showVerifiedCertificate(String details) {
        if (details == null) return;
        verifiedCertificate = details;
        String subject = details.split("\n", 2)[0].replaceFirst("^Issued to: ", "");
        binding.proxyCertificateInput.setText(subject);
        binding.proxyCertificateLayout.setError(null);
        binding.proxyCertificateLayout.setSuffixText("✓");
        binding.proxyCertificateLayout.getSuffixTextView().setContentDescription(
                getString(R.string.proxy_editor_certificate_verified));
    }

    private void verifyVisibleDraft(boolean manual) {
        if (binding == null || !binding.getRoot().isShown() || checking
                || !getViewLifecycleOwner().getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                || !viewModel.validateCurrentDraft().isValid()
                || !binding.hostInput.isEnabled()) return;
        ProxyType protocol = ProxyType.fromRaw(binding.protocolMenu.getText().toString());
        checking = true;
        binding.testProfileButton.setText(R.string.proxy_editor_testing);
        long revision = checkRevision;
        viewModel.testCurrentDraft(new MainViewModel.OperationCallback<com.example.proxyclient.util.ProxyConnectionTester.Result>() {
            @Override public void onSuccess(com.example.proxyclient.util.ProxyConnectionTester.Result result) { finish(null, result); }
            @Override public void onError(String message) { finish(message, null); }
            private void finish(String failure, com.example.proxyclient.util.ProxyConnectionTester.Result result) {
                checking = false;
                if (binding != null) binding.testProfileButton.setText(R.string.proxy_tls_test);
                if (binding == null || !binding.getRoot().isShown()) return;
                if (revision != checkRevision) { scheduleVerification(); return; }
                if (!binding.hostInput.isEnabled()) return;
                if (manual || (failure != null && !isEndpointFailure(failure))) {
                    showTestResult(failure == null, failure == null
                            ? (BuildConfig.DEBUG ? result.message : getString(R.string.proxy_tls_test_passed))
                            : connectionMessage(failure));
                }
                if (failure != null) {
                    if (binding.authSwitch.isChecked() && (failure.contains("rejected authentication.")
                            || failure.startsWith("SOCKS5 credentials"))) {
                        binding.usernameLayout.setError(getString(R.string.proxy_review_credentials));
                        binding.passwordLayout.setError(getString(R.string.proxy_review_credentials));
                    } else if (!protocol.tls || isEndpointFailure(failure)) {
                        binding.hostLayout.setError(getString(R.string.proxy_unverified_endpoint));
                        binding.portLayout.setError(getString(R.string.proxy_review_port));
                    }
                    return;
                }
                showVerifiedCertificate(result.certificate);
                // A successful HTTP CONNECT does not prove that the proxy checked credentials.
                if (!protocol.http && binding.authSwitch.isChecked()) {
                    for (com.google.android.material.textfield.TextInputLayout field :
                            new com.google.android.material.textfield.TextInputLayout[]{binding.usernameLayout, binding.passwordLayout}) {
                        field.setSuffixText("✓");
                        field.setSuffixTextColor(android.content.res.ColorStateList.valueOf(0xff318553));
                        field.getSuffixTextView().setContentDescription(getString(R.string.proxy_auth_verified));
                    }
                }
                for (com.google.android.material.textfield.TextInputLayout field :
                        new com.google.android.material.textfield.TextInputLayout[]{binding.hostLayout, binding.portLayout}) {
                    field.setEndIconMode(com.google.android.material.textfield.TextInputLayout.END_ICON_CUSTOM);
                    field.setEndIconDrawable(R.drawable.action_check);
                    field.setEndIconTintList(android.content.res.ColorStateList.valueOf(0xff318553));
                    field.setEndIconContentDescription(R.string.proxy_endpoint_verified);
                }
            }
        });
    }

    private void toggleAdvanced() {
        int visibility = binding.advancedContent.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
        binding.advancedContent.setVisibility(visibility);
        binding.advancedChevron.animate().rotation(visibility == View.VISIBLE ? 180f : 0f)
                .setDuration(150).start();
        binding.advancedHeader.setContentDescription(getString(visibility == View.VISIBLE
                ? R.string.proxy_advanced_expanded : R.string.proxy_advanced_collapsed));
    }

    private void hideTestResult() {
        if (binding != null) {
            binding.testResultCard.setVisibility(View.GONE);
        }
    }

    private boolean isEndpointFailure(String message) {
        return message.startsWith("Cannot reach") || message.startsWith("Unable to reach");
    }

    private String connectionMessage(String raw) {
        if (BuildConfig.DEBUG) return raw;
        String message = raw == null ? "" : raw.toLowerCase(java.util.Locale.ROOT);
        if (message.contains("fingerprint")) return getString(R.string.proxy_editor_certificate_changed);
        if (message.contains("rejected authentication") || message.contains("credentials"))
            return getString(R.string.proxy_editor_login_failed);
        if (message.contains("timed out")) return getString(R.string.proxy_editor_timeout);
        if (message.contains("https test site")) return getString(R.string.proxy_editor_connection_failed);
        if (message.contains("certificate") || message.contains("tls"))
            return getString(R.string.proxy_editor_certificate_failed);
        return getString(R.string.proxy_editor_connection_failed);
    }

    private void showTestResult(boolean success, String message) {
        binding.testResultCard.setVisibility(View.VISIBLE);
        binding.testResultTitle.setText(success
                ? (BuildConfig.DEBUG ? R.string.test_success_title : R.string.proxy_editor_test_connected)
                : R.string.test_failed_title);
        binding.testResultBody.setText(message);
        binding.testResultBody.setVisibility(success && !BuildConfig.DEBUG ? View.GONE : View.VISIBLE);
    }

    private void updateField(com.google.android.material.textfield.TextInputEditText editText, String value) {
        String current = editText.getText() == null ? "" : editText.getText().toString();
        String target = value == null ? "" : value;
        if (!Objects.equals(current, target)) {
            editText.setText(target);
            editText.setSelection(editText.getText() == null ? 0 : editText.getText().length());
        }
    }

    private String valueOf(com.google.android.material.textfield.TextInputEditText editText) {
        return editText.getText() == null ? "" : editText.getText().toString().trim();
    }

    private abstract static class SimpleTextWatcher implements TextWatcher {
        @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
        @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
    }
}
