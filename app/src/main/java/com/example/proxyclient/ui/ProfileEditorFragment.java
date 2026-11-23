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

        setupListeners();
        binding.proxyTypeGroup.check(R.id.radioSocks5);
        binding.splitModeGroup.check(R.id.radioAllApps);
        binding.savedProfilesInput.setThreshold(0);
        binding.advancedContent.setVisibility(View.GONE);

        binding.advancedHeader.setOnClickListener(v -> toggleAdvanced());
        binding.saveProfileButton.setOnClickListener(v -> viewModel.saveCurrentDraft(() -> {
            hideTestResult();
            Toast.makeText(requireContext(), R.string.profile_saved, Toast.LENGTH_SHORT).show();
        }));
        binding.deleteProfileButton.setOnClickListener(v -> viewModel.cancelProfileEditing(this::hideTestResult));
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
        binding.testProfileButton.setOnClickListener(v -> {
            binding.testProfileButton.setEnabled(false);
            binding.testResultCard.setVisibility(View.VISIBLE);
            binding.testResultTitle.setText(R.string.testing_connection);
            binding.testResultBody.setText(R.string.testing_connection_body);
            viewModel.testCurrentDraft(new MainViewModel.OperationCallback<com.example.proxyclient.util.ProxyConnectionTester.Result>() {
                @Override
                public void onSuccess(com.example.proxyclient.util.ProxyConnectionTester.Result value) {
                    binding.testProfileButton.setEnabled(true);
                    showTestResult(true, value.message);
                }

                @Override
                public void onError(String message) {
                    binding.testProfileButton.setEnabled(true);
                    showTestResult(false, message);
                }
            });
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

        viewModel.getDraftLiveData().observe(getViewLifecycleOwner(), this::bindDraft);
        viewModel.getEditorUiState().observe(getViewLifecycleOwner(), this::renderEditorUiState);
        viewModel.getValidationState().observe(getViewLifecycleOwner(), state -> {
            binding.profileNameLayout.setError(state.profileNameError);
            binding.hostLayout.setError(state.hostError);
            binding.portLayout.setError(state.portError);
            binding.usernameLayout.setError(state.usernameError);
            binding.passwordLayout.setError(state.passwordError);
            binding.dnsLayout.setError(state.dnsError);
            binding.udpRelayLayout.setError(state.udpRelayError);
            binding.splitAppsError.setText(state.splitAppsError == null ? "" : state.splitAppsError);
        });
        viewModel.getHttpWarningLiveData().observe(getViewLifecycleOwner(), warning -> {
            binding.httpModeWarning.setText(warning == null ? "" : warning);
            binding.httpModeWarning.setVisibility(warning == null || warning.isEmpty() ? View.GONE : View.VISIBLE);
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
        updateField(binding.portInput, draft.port);
        if (binding.authSwitch.isChecked() != draft.authEnabled) {
            binding.authSwitch.setChecked(draft.authEnabled);
        }
        binding.authFieldsGroup.setVisibility(draft.authEnabled ? View.VISIBLE : View.GONE);
        updateField(binding.usernameInput, draft.username);
        updateField(binding.passwordInput, draft.password);
        updateField(binding.dnsInput, draft.dnsResolver);
        updateField(binding.udpRelayInput, draft.udpGatewayEndpoint);
        if (!binding.autoReconnectSwitch.isChecked()) {
            binding.autoReconnectSwitch.setChecked(true);
        }
        int expectedType = com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType) == com.example.proxyclient.engine.ProxyType.HTTP ? R.id.radioHttp : R.id.radioSocks5;
        if (binding.proxyTypeGroup.getCheckedChipId() != expectedType) {
            binding.proxyTypeGroup.check(expectedType);
        }
        binding.iproyalSwitch.setChecked(draft.forceIproyal);
        binding.iproyalSwitch.setVisibility(expectedType == R.id.radioSocks5 ? View.VISIBLE : View.GONE);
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
        binding.profileActionRow.setVisibility(state.showActions ? View.VISIBLE : View.GONE);
        binding.saveProfileButton.setText(state.primaryTextRes);
        binding.deleteProfileButton.setText(state.secondaryTextRes);
        binding.saveProfileButton.setEnabled(state.primaryEnabled);
    }

    private void setEditorEnabled(boolean enabled) {
        binding.savedProfilesInput.setEnabled(enabled);
        binding.profileNameInput.setEnabled(enabled);
        binding.hostInput.setEnabled(enabled);
        binding.portInput.setEnabled(enabled);
        binding.authSwitch.setEnabled(enabled);
        binding.iproyalSwitch.setEnabled(enabled);
        binding.usernameInput.setEnabled(enabled);
        binding.passwordInput.setEnabled(enabled);
        binding.dnsInput.setEnabled(enabled);
        binding.udpRelayInput.setEnabled(enabled);
        binding.autoReconnectSwitch.setEnabled(false);
        binding.radioSocks5.setEnabled(enabled);
        binding.radioHttp.setEnabled(enabled);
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
        binding.testProfileButton.setEnabled(enabled);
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
        draft.port = valueOf(binding.portInput);
        draft.authEnabled = binding.authSwitch.isChecked();
        draft.username = valueOf(binding.usernameInput);
        draft.password = valueOf(binding.passwordInput);
        draft.dnsResolver = valueOf(binding.dnsInput);
        draft.udpGatewayEndpoint = valueOf(binding.udpRelayInput);
        draft.autoReconnect = true;
        draft.proxyType = binding.proxyTypeGroup.getCheckedChipId() == R.id.radioHttp ? "HTTP" : "SOCKS5";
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

    private void toggleAdvanced() {
        int visibility = binding.advancedContent.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE;
        binding.advancedContent.setVisibility(visibility);
        binding.advancedChevron.setRotation(visibility == View.VISIBLE ? 180f : 0f);
    }

    private void hideTestResult() {
        if (binding != null) {
            binding.testResultCard.setVisibility(View.GONE);
        }
    }

    private void showTestResult(boolean success, String message) {
        binding.testResultCard.setVisibility(View.VISIBLE);
        binding.testResultTitle.setText(success ? R.string.test_success_title : R.string.test_failed_title);
        binding.testResultBody.setText(message);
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
