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
        binding = DialogSettingsV6Binding.inflate(LayoutInflater.from(requireContext()));
        settings = new SettingsRepository(requireContext()).get();
        bindSettings();

        binding.openVpnSettingsButton.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_VPN_SETTINGS)));
        binding.openBatterySettingsButton.setOnClickListener(v -> startActivity(NetworkUtils.buildBatteryOptimisationIntent(requireContext())));
        binding.privacySummaryButton.setOnClickListener(v -> new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.privacy_center)
                .setMessage(R.string.privacy_summary_body)
                .setPositiveButton(android.R.string.ok, null)
                .show());

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.settings_title)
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
        binding.themeSystemChip.setChecked(settings.themeMode == AppSettings.THEME_SYSTEM);
        binding.themeDarkChip.setChecked(settings.themeMode == AppSettings.THEME_DARK);
        binding.themeLightChip.setChecked(settings.themeMode == AppSettings.THEME_LIGHT);
        binding.killSwitchSwitch.setChecked(settings.killSwitchEnabled);
        binding.strictKillSwitchSwitch.setChecked(settings.strictKillSwitchEnabled);
        binding.autoBootSwitch.setChecked(settings.autoConnectOnBoot);
        binding.autoMobileSwitch.setChecked(settings.autoConnectOnMobileData);
        binding.autoWifiSwitch.setChecked(settings.autoConnectOnTrustedWifi);
        binding.trustedWifiInput.setText(settings.trustedWifiCsv);
        binding.preferIpv6Switch.setChecked(settings.preferIpv6);
        binding.debugSwitch.setChecked(settings.debugMode);
        binding.analyticsSwitch.setChecked(settings.analyticsOptIn);
        binding.crashSwitch.setChecked(settings.crashReportingOptIn);
        binding.disconnectMinutesInput.setText(settings.disconnectAfterMinutes <= 0 ? "" : String.valueOf(settings.disconnectAfterMinutes));
    }

    private void saveSettings() {
        settings.themeMode = binding.themeDarkChip.isChecked() ? AppSettings.THEME_DARK
                : binding.themeLightChip.isChecked() ? AppSettings.THEME_LIGHT
                : AppSettings.THEME_SYSTEM;
        settings.killSwitchEnabled = binding.killSwitchSwitch.isChecked();
        settings.strictKillSwitchEnabled = binding.strictKillSwitchSwitch.isChecked();
        settings.autoConnectOnBoot = binding.autoBootSwitch.isChecked();
        settings.autoConnectOnMobileData = binding.autoMobileSwitch.isChecked();
        settings.autoConnectOnTrustedWifi = binding.autoWifiSwitch.isChecked();
        settings.trustedWifiCsv = binding.trustedWifiInput.getText() == null ? "" : binding.trustedWifiInput.getText().toString().trim();
        settings.preferIpv6 = binding.preferIpv6Switch.isChecked();
        settings.debugMode = binding.debugSwitch.isChecked();
        settings.analyticsOptIn = binding.analyticsSwitch.isChecked();
        settings.crashReportingOptIn = binding.crashSwitch.isChecked();
        try {
            settings.disconnectAfterMinutes = binding.disconnectMinutesInput.getText() == null || binding.disconnectMinutesInput.getText().toString().trim().isEmpty()
                    ? 0 : Integer.parseInt(binding.disconnectMinutesInput.getText().toString().trim());
        } catch (NumberFormatException ignored) {
            settings.disconnectAfterMinutes = 0;
        }
        new SettingsRepository(requireContext()).save(settings);
    }
}
