package com.example.proxyclient.ui;

import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.example.proxyclient.R;
import com.example.proxyclient.data.AppSettings;
import com.example.proxyclient.data.SettingsRepository;
import com.example.proxyclient.databinding.DialogSettingsV6Binding;
import com.example.proxyclient.util.NetworkUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class AppSettingsDialogFragment extends DialogFragment {

    public interface Host {
        void onSettingsApplied();
    }

    private DialogSettingsV6Binding binding;
    private AppSettings settings;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        android.content.Context themed = new androidx.appcompat.view.ContextThemeWrapper(requireContext(), R.style.ReferenceSurface);
        binding = DialogSettingsV6Binding.inflate(LayoutInflater.from(themed));
        settings = new SettingsRepository(requireContext()).get();
        bindSettings();
        binding.openVpnSettingsButton.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)));
        binding.openBatterySettingsButton.setOnClickListener(v -> startActivity(NetworkUtils.buildBatteryOptimisationIntent(requireContext())));
        binding.privacySummaryButton.setOnClickListener(v -> new MaterialAlertDialogBuilder(themed)
                .setTitle(R.string.privacy_center)
                .setMessage(R.string.privacy_summary_body)
                .setPositiveButton(android.R.string.ok, null)
                .show());

        return new MaterialAlertDialogBuilder(themed)
                .setTitle(R.string.settings_controls_label)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.save_settings, (dialog, which) -> {
                    saveSettings();
                    if (getActivity() instanceof Host) {
                        ((Host) getActivity()).onSettingsApplied();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .create();
    }

    private void bindSettings() {
        binding.killSwitchSwitch.setChecked(settings.killSwitchEnabled);
        binding.strictKillSwitchSwitch.setChecked(settings.strictKillSwitchEnabled);
        binding.autoBootSwitch.setChecked(settings.autoConnectOnBoot);
        binding.preferIpv6Switch.setChecked(settings.preferIpv6);
    }

    private void saveSettings() {
        settings.killSwitchEnabled = binding.killSwitchSwitch.isChecked();
        settings.strictKillSwitchEnabled = binding.strictKillSwitchSwitch.isChecked();
        settings.autoConnectOnBoot = binding.autoBootSwitch.isChecked();
        settings.preferIpv6 = binding.preferIpv6Switch.isChecked();
        new SettingsRepository(requireContext()).save(settings);
    }
}
