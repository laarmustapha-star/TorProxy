package com.example.proxyclient.ui;

import android.app.Application;
import android.net.VpnService;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.example.proxyclient.data.AppDatabase;
import com.example.proxyclient.data.AppSettings;
import com.example.proxyclient.data.ProfileEntity;
import com.example.proxyclient.data.ProfileRepository;
import com.example.proxyclient.data.SettingsRepository;
import com.example.proxyclient.security.CryptoManager;
import com.example.proxyclient.security.ProfileExportManager;
import com.example.proxyclient.security.SecretStore;
import com.example.proxyclient.service.ConnectionController;
import com.example.proxyclient.service.ConnectionSnapshot;
import com.example.proxyclient.util.DiagnosticsRunner;
import com.example.proxyclient.util.ProxyConnectionTester;
import com.example.proxyclient.util.SplitTunnelMode;
import com.example.proxyclient.util.SplitTunnelStore;
import com.example.proxyclient.util.Validators;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainViewModel extends AndroidViewModel {

    private final ProfileRepository profileRepository;
    private final SecretStore secretStore;
    private final SplitTunnelStore splitTunnelStore;
    private final ProfileExportManager profileExportManager;
    private final SettingsRepository settingsRepository;
    private final ConnectionController connectionController;
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final android.os.Handler mainHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    private final MutableLiveData<ProfileDraft> draftLiveData = new MutableLiveData<>(ProfileDraft.defaults());
    private final MutableLiveData<ValidationState> validationState = new MutableLiveData<>(new ValidationState());
    private final MutableLiveData<String> httpWarningLiveData = new MutableLiveData<>();
    private final MutableLiveData<EditorUiState> editorUiState = new MutableLiveData<>(EditorUiState.hidden());

    private volatile List<ProfileExportManager.ImportedProfile> pendingImportedProfiles = new ArrayList<>();
    @Nullable private ProfileDraft committedDraft = null;
    @Nullable private ProfileDraft preNewDraftSnapshot = null;
    private boolean newDraftMode = false;
    private boolean explicitEditMode = false;

    public MainViewModel(Application application) {
        super(application);
        AppDatabase database = AppDatabase.get(application);
        this.profileRepository = new ProfileRepository(database.profileDao());
        this.secretStore = new SecretStore(application);
        this.splitTunnelStore = new SplitTunnelStore(application);
        this.profileExportManager = new ProfileExportManager(new CryptoManager(), secretStore, splitTunnelStore);
        this.settingsRepository = new SettingsRepository(application);
        this.connectionController = ConnectionController.get();
        loadLastUsedProfile();
    }

    @Override
    protected void onCleared() {
        // Drain accepted operations; the shared repository remains available to callbacks.
        ioExecutor.shutdown();
        super.onCleared();
    }

    public LiveData<ProfileDraft> getDraftLiveData() {
        return draftLiveData;
    }

    public LiveData<ValidationState> getValidationState() {
        return validationState;
    }

    public LiveData<ConnectionSnapshot> getConnectionSnapshot() {
        return connectionController.getSnapshot();
    }

    public LiveData<List<String>> getLogs() {
        return connectionController.getLogLines();
    }

    public LiveData<List<ProfileEntity>> getProfiles() {
        return profileRepository.observeProfiles();
    }

    public LiveData<String> getHttpWarningLiveData() {
        return httpWarningLiveData;
    }

    public LiveData<EditorUiState> getEditorUiState() {
        return editorUiState;
    }

    @NonNull
    public AppSettings getSettings() {
        return settingsRepository.get();
    }

    public void saveSettings(@NonNull AppSettings settings) {
        settingsRepository.save(settings);
    }

    public void markOnboardingComplete() {
        settingsRepository.markOnboardingComplete();
    }

    private void runOnMainThread(@NonNull Runnable action) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(action);
        }
    }

    private void applyDraftState(@NonNull ProfileDraft draft) {
        applyDraftState(draft, null);
    }

    private void applyDraftState(@NonNull ProfileDraft draft, @Nullable Runnable afterApply) {
        runOnMainThread(() -> {
            draftLiveData.setValue(draft);
            validationState.setValue(validate(draft));
            updateHttpWarning(draft);
            refreshEditorUiState(draft);
            if (afterApply != null) {
                afterApply.run();
            }
        });
    }

    public void updateDraft(ProfileDraft draft) {
        if (draft.allowedApps == null) {
            draft.allowedApps = new ArrayList<>();
        }
        draft.splitTunnelMode = SplitTunnelMode.sanitize(draft.splitTunnelMode);
        applyDraftState(draft);
    }

    public void updateAllowedApps(List<String> packages) {
        ProfileDraft current = draftLiveData.getValue() == null ? ProfileDraft.defaults() : draftLiveData.getValue();
        ProfileDraft updated = cloneDraft(current);
        updated.allowedApps = new ArrayList<>(packages == null ? new ArrayList<>() : packages);
        updateDraft(updated);
    }

    public void updateSplitTunnelMode(@NonNull String mode) {
        ProfileDraft current = draftLiveData.getValue() == null ? ProfileDraft.defaults() : draftLiveData.getValue();
        ProfileDraft updated = cloneDraft(current);
        updated.splitTunnelMode = SplitTunnelMode.sanitize(mode);
        if (!SplitTunnelMode.usesSelectedApps(updated.splitTunnelMode)) {
            updated.allowedApps = new ArrayList<>();
        }
        updateDraft(updated);
    }

    private long profileSelection; // Only read or advanced on the main thread.

    public void createNewDraft() {
        profileSelection++;
        ProfileDraft current = draftLiveData.getValue();
        if (current != null && hasMeaningfulInput(current)) {
            preNewDraftSnapshot = cloneDraft(current);
        } else if (committedDraft != null && hasMeaningfulInput(committedDraft)) {
            preNewDraftSnapshot = cloneDraft(committedDraft);
        } else {
            preNewDraftSnapshot = null;
        }

        ProfileDraft draft = ProfileDraft.defaults();
        if (current != null) {
            draft.proxyType = current.proxyType;
            draft.dnsResolver = current.dnsResolver;
            draft.autoReconnect = current.autoReconnect;
            draft.udpGatewayEndpoint = current.udpGatewayEndpoint;
            draft.splitTunnelMode = current.splitTunnelMode;
        }
        newDraftMode = true;
        explicitEditMode = true;
        updateDraft(draft);
    }

    public void enterEditMode() {
        ProfileDraft current = draftLiveData.getValue();
        if (!newDraftMode) {
            explicitEditMode = true;
            refreshEditorUiState(current);
        }
    }

    public void cancelProfileEditing(@Nullable Runnable onComplete) {
        ProfileDraft restore;
        if (newDraftMode) {
            restore = preNewDraftSnapshot != null ? cloneDraft(preNewDraftSnapshot) : ProfileDraft.defaults();
        } else {
            restore = committedDraft != null ? cloneDraft(committedDraft) : ProfileDraft.defaults();
        }
        newDraftMode = false;
        explicitEditMode = false;
        preNewDraftSnapshot = null;
        committedDraft = isPersistedDraft(restore) ? cloneDraft(restore) : null;
        updateDraft(restore);
        if (onComplete != null) {
            mainHandler.post(onComplete);
        }
    }

    public void loadProfile(String id) { loadProfile(id, null); }

    public void loadProfile(String id, @Nullable Runnable onLoaded) {
        final long ticket = ++profileSelection;
        profileRepository.getById(id, entity -> {
            if (entity == null) {
                return;
            }
            String username = secretStore.getUsername(entity.id);
            String password = secretStore.getPassword(entity.id);
            ProfileDraft loaded = ProfileDraft.fromEntity(entity, username, password);
            loaded.allowedApps = splitTunnelStore.getAllowedApps(entity.id);
            runOnMainThread(() -> {
                if (ticket != profileSelection) return;
            committedDraft = cloneDraft(loaded);
            newDraftMode = false;
            explicitEditMode = false;
            preNewDraftSnapshot = null;
            applyDraftState(loaded, () -> {
                profileRepository.markLastUsed(id, null);
                if (onLoaded != null) onLoaded.run();
            });
            });
        });
    }

    public ValidationState validateCurrentDraft() {
        ProfileDraft draft = draftLiveData.getValue() == null ? ProfileDraft.defaults() : draftLiveData.getValue();
        ValidationState state = validate(draft);
        validationState.setValue(state);
        return state;
    }

    public void saveCurrentDraft(@Nullable Runnable onComplete) {
        saveCurrentDraft(new OperationCallback<ProfileDraft>() {
            @Override
            public void onSuccess(ProfileDraft value) {
                if (onComplete != null) {
                    onComplete.run();
                }
            }

            @Override
            public void onError(String message) {
                // Validation and duplicate-name errors are already reflected in LiveData.
            }
        });
    }

    public void saveCurrentDraft(@Nullable OperationCallback<ProfileDraft> callback) {
        ProfileDraft current = draftLiveData.getValue() == null ? ProfileDraft.defaults() : draftLiveData.getValue();
        ProfileDraft draft = cloneDraft(current);
        ValidationState currentValidation = validate(draft);
        if (!currentValidation.isValid()) {
            runOnMainThread(() -> validationState.setValue(currentValidation));
            if (callback != null) {
                callbackOnError(callback, "Fix the highlighted profile fields first.");
            }
            return;
        }

        if (trim(draft.name).isEmpty()) {
            profileRepository.getAllProfiles(profiles -> {
                Set<String> usedNames = new HashSet<>();
                if (profiles != null) {
                    for (ProfileEntity profile : profiles) {
                        if (!Objects.equals(profile.id, draft.id)) {
                            usedNames.add(trim(profile.name).toLowerCase(java.util.Locale.ROOT));
                        }
                    }
                }
                int number = 1;
                while (usedNames.contains(("Profile " + number).toLowerCase(java.util.Locale.ROOT))) {
                    number++;
                }
                draft.name = "Profile " + number;
                saveNamedDraft(draft, callback);
            });
            return;
        }
        saveNamedDraft(draft, callback);
    }

    private void saveNamedDraft(ProfileDraft draft, @Nullable OperationCallback<ProfileDraft> callback) {
        ProfileEntity entity = draft.toEntity();
        profileRepository.nameExists(entity.name, entity.id, exists -> {
            if (exists) {
                ValidationState duplicate = validate(draft);
                duplicate.profileNameError = "Choose a unique profile name";
                runOnMainThread(() -> validationState.setValue(duplicate));
                if (callback != null) {
                    callbackOnError(callback, "Choose a unique profile name");
                }
                return;
            }
            profileRepository.upsert(entity, () -> {
                android.content.SharedPreferences overlay = getApplication().getSharedPreferences(SettingsRepository.PREFS, 0);
                if (entity.id.equals(overlay.getString("outside_saved_rotation_id", ""))
                        && entity.port != overlay.getInt("outside_saved_rotation_port", 0)) {
                    overlay.edit().remove("outside_saved_rotation_id").remove("outside_saved_rotation_port").apply();
                }
                if (draft.authEnabled) {
                    secretStore.saveCredentials(entity.id, draft.username, draft.password);
                } else {
                    secretStore.deleteCredentials(entity.id);
                }
                splitTunnelStore.saveAllowedApps(entity.id, draft.allowedApps == null ? new ArrayList<>() : draft.allowedApps);
                ProfileDraft saved = ProfileDraft.fromEntity(entity, draft.username, draft.password);
                saved.allowedApps = new ArrayList<>(draft.allowedApps == null ? new ArrayList<>() : draft.allowedApps);
                committedDraft = cloneDraft(saved);
                newDraftMode = false;
                explicitEditMode = false;
                preNewDraftSnapshot = null;
                applyDraftState(saved, () -> {
                    if (callback != null) {
                        callback.onSuccess(saved);
                    }
                });
            });
        });
    }

    /** Delete the row identified by the gesture, never an asynchronously selected draft. */
    public void deleteSavedProxy(@NonNull String id) {
        if (connectionController.getCurrentSnapshot().state.isActive()) return;
        ProfileDraft d = draftLiveData.getValue();
        if (d != null && id.equals(d.id)) profileSelection++;
        profileRepository.delete(id, () -> {
            secretStore.deleteCredentials(id);
            splitTunnelStore.delete(id);
            runOnMainThread(() -> {
                ProfileDraft now = draftLiveData.getValue();
                if (now == null || !id.equals(now.id)) return;
                committedDraft = null; preNewDraftSnapshot = null;
                explicitEditMode = false; newDraftMode = false;
                applyDraftState(ProfileDraft.defaults());
            });
        });
    }

    public void deleteCurrentProfile(@Nullable Runnable onComplete) {
        ProfileDraft draft = draftLiveData.getValue();
        if (draft == null || draft.id == null || draft.id.trim().isEmpty()) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }
        profileRepository.delete(draft.id, () -> {
            secretStore.deleteCredentials(draft.id);
            splitTunnelStore.delete(draft.id);
            profileRepository.getAllProfiles(allProfiles -> {
                if (allProfiles == null || allProfiles.isEmpty()) {
                    committedDraft = null;
                    newDraftMode = false;
                    explicitEditMode = false;
                    preNewDraftSnapshot = null;
                    ProfileDraft empty = ProfileDraft.defaults();
                    applyDraftState(empty);
                } else {
                    ProfileEntity replacement = allProfiles.get(0);
                    String username = secretStore.getUsername(replacement.id);
                    String password = secretStore.getPassword(replacement.id);
                    ProfileDraft loaded = ProfileDraft.fromEntity(replacement, username, password);
                    loaded.allowedApps = splitTunnelStore.getAllowedApps(replacement.id);
                    committedDraft = cloneDraft(loaded);
                    newDraftMode = false;
                    explicitEditMode = false;
                    preNewDraftSnapshot = null;
                    applyDraftState(loaded, () -> profileRepository.markLastUsed(replacement.id, null));
                }
                if (onComplete != null) {
                    mainHandler.post(onComplete);
                }
            });
        });
    }

    public void getProfilesForExport(@NonNull OperationCallback<List<ProfileEntity>> callback) {
        ioExecutor.execute(() -> profileRepository.getAllProfiles(profiles -> callbackOnSuccess(callback, profiles == null ? new ArrayList<>() : profiles)));
    }

    @Nullable
    public android.content.Intent getVpnPrepareIntent() {
        return VpnService.prepare(getApplication());
    }

    private final java.util.concurrent.atomic.AtomicLong userCommand = new java.util.concurrent.atomic.AtomicLong();

    public void resumeSavedProfile(String id, int port) {
        ProfileDraft current = draftLiveData.getValue();
        if (current == null || !id.equals(current.id) || connectionController.getCurrentSnapshot().state.isActive()) return;
        ProfileDraft session = cloneDraft(current);
        if (port >= 10000 && port <= 20000 && session.name != null && session.name.trim().toLowerCase(java.util.Locale.ROOT).startsWith("dataimpulse")) {
            session.port = String.valueOf(port);
        }
        if (validate(session).isValid()) {
            userCommand.incrementAndGet();
            connectionController.requestConnect(getApplication(), session);
        }
    }

    public void refreshSavedOverlayPort() {
        ProfileDraft current = draftLiveData.getValue();
        if (current == null || committedDraft == null || newDraftMode || explicitEditMode || hasUnsavedChanges(current)) return;
        android.content.SharedPreferences prefs = getApplication().getSharedPreferences(SettingsRepository.PREFS, 0);
        int port = prefs.getInt("outside_saved_rotation_port", 0);
        if (port < 10000 || port > 20000 || !current.id.equals(prefs.getString("outside_saved_rotation_id", ""))) return;
        if (port == current.getPortOrDefault()) return;
        ProfileDraft refreshed = cloneDraft(current);
        refreshed.port = String.valueOf(port);
        committedDraft = cloneDraft(refreshed);
        applyDraftState(refreshed);
    }

    public void requestConnect() {
        refreshSavedOverlayPort();
        final long command = userCommand.incrementAndGet();
        ValidationState state = validateCurrentDraft();
        if (!state.isValid()) {
            return;
        }
        saveCurrentDraft(new OperationCallback<ProfileDraft>() {
            @Override
            public void onSuccess(ProfileDraft value) {
                if (command != userCommand.get()) return;
                android.content.SharedPreferences overlay = getApplication().getSharedPreferences(SettingsRepository.PREFS, 0);
                int stagedPort = overlay.getInt("outside_next_port", 0);
                if (stagedPort >= 10000 && stagedPort <= 20000
                        && value.id.equals(overlay.getString("outside_last_profile", ""))
                        && value.name != null
                        && value.name.trim().toLowerCase(java.util.Locale.ROOT).startsWith("dataimpulse")) {
                    ProfileDraft session = cloneDraft(value);
                    session.port = String.valueOf(stagedPort);
                    connectionController.requestConnect(getApplication(), session);
                } else {
                    connectionController.requestConnect(getApplication(), value);
                }
            }

            @Override
            public void onError(String message) {
                // The UI already reflects the reason the profile could not be saved.
            }
        });
    }

    public void requestDisconnect() {
        userCommand.incrementAndGet();
        connectionController.requestDisconnect(getApplication());
    }

    public void reviewProxyCertificate(@NonNull OperationCallback<ProxyConnectionTester.Result> callback) {
        ProfileDraft draft = draftLiveData.getValue();
        if (draft == null) return;
        ProfileDraft copy = cloneDraft(draft);
        ioExecutor.execute(() -> callbackOnSuccess(callback, ProxyConnectionTester.reviewProxyCertificate(copy, 5_000)));
    }

    public void inspectProxyCertificate(@NonNull OperationCallback<ProxyConnectionTester.Result> callback) {
        ProfileDraft draft = draftLiveData.getValue();
        if (draft == null) return;
        ProfileDraft copy = cloneDraft(draft);
        ioExecutor.execute(() -> callbackOnSuccess(callback,
                ProxyConnectionTester.inspectProxyCertificate(copy, 5_000)));
    }

    public void testCurrentDraft(@NonNull OperationCallback<ProxyConnectionTester.Result> callback) {
        ProfileDraft draft = draftLiveData.getValue() == null ? ProfileDraft.defaults() : draftLiveData.getValue();
        ValidationState state = validate(draft);
        if (!state.isValid()) {
            runOnMainThread(() -> validationState.setValue(state));
            callbackOnError(callback, "Fix the highlighted profile fields first.");
            return;
        }
        ProfileDraft testDraft = cloneDraft(draft);
        ioExecutor.execute(() -> {
            ProxyConnectionTester.Result result = ProxyConnectionTester.verifyEditorDraft(testDraft, 8_000);
            if (result.available) {
                callbackOnSuccess(callback, result);
            } else {
                callbackOnError(callback, result.message);
            }
        });
    }

    public void runDiagnostics(@NonNull OperationCallback<DiagnosticsRunner.Report> callback) {
        ProfileDraft draft = draftLiveData.getValue() == null ? ProfileDraft.defaults() : draftLiveData.getValue();
        ioExecutor.execute(() -> callbackOnSuccess(callback,
                DiagnosticsRunner.run(getApplication(), draft, settingsRepository.get())));
    }

    public void exportProfiles(@NonNull List<String> selectedProfileIds,
                               @NonNull OutputStream outputStream,
                               @NonNull String passphrase,
                               @NonNull OperationCallback<Integer> callback) {
        if (selectedProfileIds.isEmpty()) {
            callbackOnError(callback, "Select at least one saved profile to export");
            return;
        }
        ioExecutor.execute(() -> profileRepository.getAllProfiles(allProfiles -> {
            try {
                List<ProfileEntity> selected = new ArrayList<>();
                Set<String> idSet = new HashSet<>(selectedProfileIds);
                for (ProfileEntity entity : allProfiles) {
                    if (idSet.contains(entity.id)) {
                        selected.add(entity);
                    }
                }
                if (selected.isEmpty()) {
                    callbackOnError(callback, "No saved profiles were found for export");
                    return;
                }
                try (OutputStream closable = outputStream) {
                    profileExportManager.exportProfiles(selected, closable, passphrase);
                }
                callbackOnSuccess(callback, selected.size());
            } catch (Exception e) {
                callbackOnError(callback, safeMessage(e, "Export failed"));
            }
        }));
    }

    public void prepareImport(@NonNull InputStream inputStream,
                              @NonNull String passphrase,
                              @NonNull OperationCallback<ImportPreview> callback) {
        ioExecutor.execute(() -> {
            try {
                List<ProfileExportManager.ImportedProfile> imported;
                try (InputStream closable = inputStream) {
                    imported = profileExportManager.importProfiles(closable, passphrase);
                }
                if (imported.isEmpty()) {
                    callbackOnError(callback, "No profiles were found in this file");
                    return;
                }
                pendingImportedProfiles = imported;

                List<String> names = new ArrayList<>();
                for (ProfileExportManager.ImportedProfile item : imported) {
                    names.add(item.entity.name);
                }
                callbackOnSuccess(callback, new ImportPreview(names, imported.size()));
            } catch (Exception e) {
                pendingImportedProfiles = new ArrayList<>();
                callbackOnError(callback, safeMessage(e, "Import failed"));
            }
        });
    }

    public void commitPreparedImport(@NonNull OperationCallback<Integer> callback) {
        ioExecutor.execute(() -> {
            try {
                List<ProfileExportManager.ImportedProfile> imported = pendingImportedProfiles;
                if (imported == null || imported.isEmpty()) {
                    callbackOnError(callback, "There is no prepared import to apply");
                    return;
                }

                profileRepository.getAllProfiles(existingProfiles -> {
                    Set<String> usedNames = new HashSet<>();
                    for (ProfileEntity existing : existingProfiles) {
                        usedNames.add(existing.name.toLowerCase());
                    }

                    List<ProfileEntity> entities = new ArrayList<>();
                    for (ProfileExportManager.ImportedProfile importedProfile : imported) {
                        ProfileEntity entity = importedProfile.entity;
                        entity.id = UUID.randomUUID().toString();
                        entity.name = makeUniqueName(entity.name, usedNames);
                        entity.lastUsed = false;
                        entities.add(entity);
                    }

                    profileRepository.upsertAll(entities, () -> {
                        for (int i = 0; i < entities.size(); i++) {
                            ProfileEntity entity = entities.get(i);
                            ProfileExportManager.ImportedProfile importedProfile = imported.get(i);
                            secretStore.saveCredentials(entity.id, importedProfile.username, importedProfile.password);
                            splitTunnelStore.saveAllowedApps(entity.id, new ArrayList<>(importedProfile.allowedPackages));
                        }

                        if (!entities.isEmpty()) {
                            ProfileEntity firstEntity = entities.get(0);
                            profileRepository.markLastUsed(firstEntity.id, null);
                            ProfileDraft loaded = ProfileDraft.fromEntity(firstEntity, imported.get(0).username, imported.get(0).password);
                            loaded.allowedApps = new ArrayList<>(imported.get(0).allowedPackages);
                            committedDraft = cloneDraft(loaded);
                            newDraftMode = false;
                            explicitEditMode = false;
                            preNewDraftSnapshot = null;
                            applyDraftState(loaded);
                        }
                        pendingImportedProfiles = new ArrayList<>();
                        callbackOnSuccess(callback, entities.size());
                    });
                });
            } catch (Exception e) {
                pendingImportedProfiles = new ArrayList<>();
                callbackOnError(callback, safeMessage(e, "Import failed"));
            }
        });
    }

    public static String describeImportedNames(List<String> names) {
        StringBuilder builder = new StringBuilder();
        for (String name : names) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append("• ").append(name);
        }
        return builder.toString();
    }

    private String makeUniqueName(String baseName, Set<String> usedNames) {
        String safeBase = (baseName == null || baseName.trim().isEmpty()) ? "Imported profile" : baseName.trim();
        String candidate = safeBase;
        int suffix = 2;
        while (usedNames.contains(candidate.toLowerCase())) {
            candidate = safeBase + " (" + suffix + ")";
            suffix++;
        }
        usedNames.add(candidate.toLowerCase());
        return candidate;
    }

    private void loadLastUsedProfile() {
        final long ticket = ++profileSelection;
        profileRepository.getLastUsed(entity -> {
            if (entity == null) {
                return;
            }
            String username = secretStore.getUsername(entity.id);
            String password = secretStore.getPassword(entity.id);
            ProfileDraft loaded = ProfileDraft.fromEntity(entity, username, password);
            loaded.allowedApps = splitTunnelStore.getAllowedApps(entity.id);
            runOnMainThread(() -> {
                if (ticket != profileSelection) return;
            committedDraft = cloneDraft(loaded);
            newDraftMode = false;
            explicitEditMode = false;
            preNewDraftSnapshot = null;
            applyDraftState(loaded);
            });
        });
    }


    private void refreshEditorUiState(@Nullable ProfileDraft draft) {
        boolean hasPersistedProfile = isPersistedDraft(committedDraft);
        boolean dirty = hasUnsavedChanges(draft);

        if (newDraftMode) {
            runOnMainThread(() -> editorUiState.setValue(new EditorUiState(true, com.example.proxyclient.R.string.create_profile, com.example.proxyclient.R.string.cancel_new, true)));
            return;
        }

        if (!hasPersistedProfile) {
            if (explicitEditMode || dirty) {
                runOnMainThread(() -> editorUiState.setValue(new EditorUiState(true, com.example.proxyclient.R.string.create_profile, com.example.proxyclient.R.string.cancel_new, true)));
            } else {
                runOnMainThread(() -> editorUiState.setValue(EditorUiState.hidden()));
            }
            return;
        }

        if (explicitEditMode || dirty) {
            runOnMainThread(() -> editorUiState.setValue(new EditorUiState(true, com.example.proxyclient.R.string.save_changes, com.example.proxyclient.R.string.cancel_edit, dirty)));
        } else {
            runOnMainThread(() -> editorUiState.setValue(EditorUiState.hidden()));
        }
    }

    private boolean hasUnsavedChanges(@Nullable ProfileDraft draft) {
        if (draft == null || committedDraft == null) {
            return hasMeaningfulInput(draft);
        }
        return !sameContent(draft, committedDraft);
    }

    private boolean hasMeaningfulInput(@Nullable ProfileDraft draft) {
        if (draft == null) {
            return false;
        }
        return notBlank(draft.name)
                || notBlank(draft.host)
                || notBlank(draft.port)
                || draft.authEnabled
                || notBlank(draft.username)
                || notBlank(draft.password)
                || (draft.dnsResolver != null && !"1.1.1.1".equals(draft.dnsResolver.trim()))
                || notBlank(draft.udpGatewayEndpoint)
                || draft.forceIproyal
                || draft.autoReconnect
                || !"SOCKS5".equalsIgnoreCase(draft.proxyType)
                || !SplitTunnelMode.ALL_APPS.equals(SplitTunnelMode.sanitize(draft.splitTunnelMode))
                || (draft.allowedApps != null && !draft.allowedApps.isEmpty());
    }

    private boolean isPersistedDraft(@Nullable ProfileDraft draft) {
        if (draft == null || newDraftMode) {
            return false;
        }
        if (committedDraft != null && notBlank(committedDraft.id) && Objects.equals(trim(draft.id), trim(committedDraft.id))) {
            return true;
        }
        return draft.createdAtEpochMs > 0L;
    }

    private boolean sameContent(@NonNull ProfileDraft a, @NonNull ProfileDraft b) {
        return Objects.equals(trim(a.id), trim(b.id))
                && Objects.equals(trim(a.name), trim(b.name))
                && Objects.equals(trim(a.proxyType), trim(b.proxyType))
                && Objects.equals(trim(a.host), trim(b.host))
                && Objects.equals(trim(a.tlsServerName), trim(b.tlsServerName))
                && Objects.equals(trim(a.tlsFingerprint), trim(b.tlsFingerprint))
                && Objects.equals(trim(a.port), trim(b.port))
                && a.authEnabled == b.authEnabled
                && Objects.equals(a.username, b.username)
                && Objects.equals(a.password, b.password)
                && Objects.equals(trim(a.getDnsResolverOrDefault()), trim(b.getDnsResolverOrDefault()))
                && Objects.equals(trim(a.getUdpGatewayEndpointOrDefault()), trim(b.getUdpGatewayEndpointOrDefault()))
                && a.forceIproyal == b.forceIproyal
                && a.autoReconnect == b.autoReconnect
                && Objects.equals(SplitTunnelMode.sanitize(a.splitTunnelMode), SplitTunnelMode.sanitize(b.splitTunnelMode))
                && sameAllowedApps(a.allowedApps, b.allowedApps);
    }

    private boolean sameAllowedApps(@Nullable List<String> first, @Nullable List<String> second) {
        List<String> a = first == null ? new ArrayList<>() : new ArrayList<>(first);
        List<String> b = second == null ? new ArrayList<>() : new ArrayList<>(second);
        return a.equals(b);
    }

    private boolean notBlank(@Nullable String value) {
        return value != null && !value.trim().isEmpty();
    }

    @NonNull
    private String trim(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    private ValidationState validate(ProfileDraft draft) {
        ValidationState state = new ValidationState();
        state.profileNameError = trim(draft.name).isEmpty() ? null : Validators.validateProfileName(draft.name);
        state.hostError = Validators.validateHost(draft.host);
        if (com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).tls) {
            state.tlsServerNameError = Validators.validateOptionalTlsServerName(draft.tlsServerName);
            if (!com.example.proxyclient.util.ProxyCertificatePin.valid(draft.tlsFingerprint)) {
                state.tlsFingerprintError = "Enter a SHA-256 fingerprint (64 hex digits).";
            }
        }
        state.portError = Validators.validatePort(draft.port);
        if (draft.authEnabled) {
            state.usernameError = Validators.validateRequired(draft.username, "Enter a username or disable authentication");
            state.passwordError = Validators.validateRequired(draft.password, "Enter a password or disable authentication");
        }
        state.dnsError = "proxy".equals(draft.dnsResolver) ? null : Validators.validateOptionalIpv4(draft.dnsResolver);
        if (!com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).http && draft.udpGatewayEndpoint != null && !draft.udpGatewayEndpoint.trim().isEmpty()) {
            String value = draft.getUdpGatewayEndpointOrDefault();
            int lastColon = value.lastIndexOf(':');
            if (lastColon <= 0 || lastColon == value.length() - 1) {
                state.udpRelayError = "UDP relay must be host:port";
            } else {
                try {
                    int udpPort = Integer.parseInt(value.substring(lastColon + 1));
                    if (udpPort < 1 || udpPort > 65535) {
                        state.udpRelayError = "UDP relay port must be 1-65535";
                    }
                } catch (Exception ignored) {
                    state.udpRelayError = "UDP relay port must be a number";
                }
            }
        }
        state.splitAppsError = SplitTunnelMode.usesSelectedApps(draft.splitTunnelMode)
                && (draft.allowedApps == null || draft.allowedApps.isEmpty())
                ? "Choose at least one app for this split-tunnel mode"
                : null;
        return state;
    }

    private void updateHttpWarning(ProfileDraft draft) {
        if (draft == null) {
            runOnMainThread(() -> httpWarningLiveData.setValue(null));
            return;
        }
        if (com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).tls) {
            runOnMainThread(() -> httpWarningLiveData.setValue(
                    "TLS mode uses proxy DNS and TCP. UDP relay is unavailable."));
            return;
        }
        if (com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType).http) {
            runOnMainThread(() -> httpWarningLiveData.setValue("HTTP mode is optimised for web and app traffic through virtual DNS. Leave Split Apps on All apps for full-device coverage."));
        } else if (com.example.proxyclient.engine.EngineConfig.usesIproyalSocksCompatibility(
                com.example.proxyclient.engine.ProxyType.fromRaw(draft.proxyType), draft.host, draft.forceIproyal)) {
            if (draft.getUdpGatewayEndpointOrDefault().isEmpty()) {
                runOnMainThread(() -> httpWarningLiveData.setValue("SOCKS5 compatibility: IPv4 and local DNS are used. UDP is blocked; browsers can retry over TCP. Configure a UDP relay for apps that require UDP."));
            } else {
                runOnMainThread(() -> httpWarningLiveData.setValue("SOCKS5 will use the configured UDP relay server for UDP/QUIC fallback."));
            }
        } else {
            runOnMainThread(() -> httpWarningLiveData.setValue(null));
        }
    }

    private ProfileDraft cloneDraft(ProfileDraft source) {
        ProfileDraft draft = new ProfileDraft();
        draft.id = source.id;
        draft.name = source.name;
        draft.proxyType = source.proxyType;
        draft.forceIproyal = source.forceIproyal;
        draft.host = source.host;
        draft.tlsServerName = source.tlsServerName;
        draft.tlsFingerprint = source.tlsFingerprint;
        draft.port = source.port;
        draft.authEnabled = source.authEnabled;
        draft.username = source.username;
        draft.password = source.password;
        draft.dnsResolver = source.dnsResolver;
        draft.udpGatewayEndpoint = source.udpGatewayEndpoint;
        draft.autoReconnect = source.autoReconnect;
        draft.splitTunnelMode = source.splitTunnelMode;
        draft.createdAtEpochMs = source.createdAtEpochMs;
        draft.updatedAtEpochMs = source.updatedAtEpochMs;
        draft.lastUsed = source.lastUsed;
        draft.allowedApps = new ArrayList<>(source.allowedApps == null ? new ArrayList<>() : source.allowedApps);
        return draft;
    }


    private <T> void callbackOnSuccess(OperationCallback<T> callback, T value) {
        mainHandler.post(() -> callback.onSuccess(value));
    }

    private <T> void callbackOnError(OperationCallback<T> callback, String message) {
        mainHandler.post(() -> callback.onError(message));
    }

    private String safeMessage(Throwable throwable, String fallback) {
        if (throwable == null || throwable.getMessage() == null || throwable.getMessage().trim().isEmpty()) {
            return fallback;
        }
        return throwable.getMessage();
    }

    public interface OperationCallback<T> {
        void onSuccess(T value);
        void onError(String message);
    }

    public static class ImportPreview {
        public final List<String> names;
        public final int count;

        public ImportPreview(List<String> names, int count) {
            this.names = names;
            this.count = count;
        }
    }

    public static class EditorUiState {
        public final boolean showActions;
        public final int primaryTextRes;
        public final int secondaryTextRes;
        public final boolean primaryEnabled;

        public EditorUiState(boolean showActions, int primaryTextRes, int secondaryTextRes, boolean primaryEnabled) {
            this.showActions = showActions;
            this.primaryTextRes = primaryTextRes;
            this.secondaryTextRes = secondaryTextRes;
            this.primaryEnabled = primaryEnabled;
        }

        public static EditorUiState hidden() {
            return new EditorUiState(false, com.example.proxyclient.R.string.save_profile, com.example.proxyclient.R.string.delete_profile, false);
        }
    }

    public static class ValidationState {
        public String profileNameError;
        public String hostError;
        public String tlsServerNameError;
        public String tlsFingerprintError;
        public String portError;
        public String usernameError;
        public String passwordError;
        public String dnsError;
        public String udpRelayError;
        public String splitAppsError;

        public boolean isValid() {
            return isEmpty(profileNameError)
                    && isEmpty(hostError)
                    && isEmpty(tlsServerNameError)
                    && isEmpty(tlsFingerprintError)
                    && isEmpty(portError)
                    && isEmpty(usernameError)
                    && isEmpty(passwordError)
                    && isEmpty(dnsError)
                    && isEmpty(udpRelayError)
                    && isEmpty(splitAppsError);
        }

        private boolean isEmpty(String value) {
            return value == null || value.isEmpty();
        }
    }
}
