package com.example.proxyclient.ui;

import android.content.Context;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.proxyclient.R;
import com.example.proxyclient.databinding.FragmentStatusBinding;
import com.example.proxyclient.service.ConnectionSnapshot;
import com.example.proxyclient.service.ConnectionState;
import com.example.proxyclient.util.TimeUtils;

import java.util.List;
import java.util.Locale;

public class StatusFragment extends Fragment {

    private static final int MAX_RENDERED_LOG_LINES = 40;

    private FragmentStatusBinding binding;
    private MainViewModel viewModel;
    private StatusActionListener listener;
    @Nullable private String lastRenderedLogs;

    public interface StatusActionListener {
        void onConnectPressed();
        void onDisconnectPressed();
        void onDiagnosePressed();
    }

    public StatusFragment() {
        super(R.layout.fragment_status);
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        if (context instanceof StatusActionListener) {
            listener = (StatusActionListener) context;
        } else {
            throw new IllegalStateException("Host activity must implement StatusActionListener");
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        binding = FragmentStatusBinding.bind(view);
        viewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);

        binding.connectButton.setOnClickListener(v -> {
            ConnectionSnapshot snapshot = viewModel.getConnectionSnapshot().getValue();
            if (snapshot != null && (snapshot.state.canDisconnect())) {
                com.example.proxyclient.engine.EngineConfig.trace("STATUS_DISCONNECT_TAP");
                listener.onDisconnectPressed();
            } else {
                listener.onConnectPressed();
            }
        });
        binding.diagnoseButton.setOnClickListener(v -> listener.onDiagnosePressed());

        viewModel.getConnectionSnapshot().observe(getViewLifecycleOwner(), this::renderSnapshot);
        viewModel.getLogs().observe(getViewLifecycleOwner(), this::renderLogs);
    }

    @Override
    public void onDestroyView() {
        binding = null;
        lastRenderedLogs = null;
        super.onDestroyView();
    }

    @Override
    public void onDetach() {
        listener = null;
        super.onDetach();
    }

    private ConnectionState previousTraceState;

    private void renderSnapshot(ConnectionSnapshot snapshot) {
        if (snapshot == null || binding == null) {
            return;
        }
        if (previousTraceState != snapshot.state) {
            previousTraceState = snapshot.state;
            com.example.proxyclient.engine.EngineConfig.trace("UI_RENDER_" + snapshot.state.name());
        }
        String profileName = snapshot.currentProfileName == null ? getString(R.string.none_label) : snapshot.currentProfileName;
        String detail = snapshot.detail == null ? getString(R.string.none_label) : snapshot.detail;
        String error = snapshot.lastError == null ? getString(R.string.none_label) : snapshot.lastError;

        binding.profileValue.setText(profileName);
        binding.detailValue.setText(detail);
        binding.errorValue.setText(error);
        binding.txValue.setText(TimeUtils.formatBytes(requireContext(), snapshot.txBytes));
        binding.rxValue.setText(TimeUtils.formatBytes(requireContext(), snapshot.rxBytes));
        binding.durationValue.setText(formatDuration(snapshot.connectedSinceEpochMs));

        boolean connectedLike = snapshot.state.canDisconnect();
        binding.connectButton.setText(connectedLike ? R.string.disconnect : R.string.connect);
        binding.connectButton.setEnabled(snapshot.state != ConnectionState.DISCONNECTING);

        binding.statusPill.setText(snapshot.state == ConnectionState.DEGRADED && snapshot.detail != null
                ? snapshot.detail : getStatusLabel(snapshot.state));
        binding.protectionSummary.setText(getProtectionSummary(snapshot.state));
        binding.statusPill.setBackgroundTintList(ContextCompat.getColorStateList(requireContext(), getStatusPillColor(snapshot.state)));
        ViewCompat.setBackgroundTintList(binding.statusDot, ContextCompat.getColorStateList(requireContext(), getStatusDotColor(snapshot.state)));

        boolean hasError = snapshot.lastError != null && !snapshot.lastError.trim().isEmpty();
        binding.errorBanner.setVisibility(hasError ? View.VISIBLE : View.GONE);
        binding.errorBannerText.setText(hasError ? snapshot.lastError : "");
    }

    private String getStatusLabel(ConnectionState state) {
        switch (state) {
            case CONNECTED:
                return getString(R.string.status_connected);
            case DEGRADED:
                return getString(R.string.status_degraded);
            case ERROR:
                return getString(R.string.status_error);
            case DISCONNECTING:
                return getString(R.string.status_disconnecting);
            case RECONNECTING:
                return getString(R.string.status_reconnecting);
            case VERIFYING_DNS:
            case STARTING_ENGINE:
            case ESTABLISHING_TUN:
            case PREPARING_VPN:
            case VALIDATING:
                return getString(R.string.status_connecting);
            case IDLE:
            default:
                return getString(R.string.status_idle);
        }
    }

    private String getProtectionSummary(ConnectionState state) {
        switch (state) {
            case CONNECTED:
                return getString(R.string.protection_summary_connected);
            case DEGRADED:
                return getString(R.string.protection_summary_degraded);
            case RECONNECTING:
                return getString(R.string.protection_summary_reconnecting);
            case ERROR:
                return getString(R.string.protection_summary_error);
            default:
                return getString(R.string.protection_summary_idle);
        }
    }

    private int getStatusPillColor(ConnectionState state) {
        switch (state) {
            case CONNECTED:
                return R.color.status_connected_bg;
            case DEGRADED:
                return R.color.status_degraded_bg;
            case ERROR:
                return R.color.status_error_bg;
            default:
                return R.color.status_idle_bg;
        }
    }

    private int getStatusDotColor(ConnectionState state) {
        switch (state) {
            case CONNECTED:
                return R.color.status_connected_dot;
            case DEGRADED:
                return R.color.status_degraded_dot;
            case ERROR:
                return R.color.status_error_dot;
            default:
                return R.color.status_idle_dot;
        }
    }

    private String formatDuration(long connectedSinceEpochMs) {
        if (connectedSinceEpochMs <= 0L) {
            return getString(R.string.none_label);
        }
        long seconds = Math.max(0L, (System.currentTimeMillis() - connectedSinceEpochMs) / 1000L);
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long remaining = seconds % 60L;
        if (hours > 0) {
            return String.format(Locale.getDefault(), "%dh %02dm %02ds", hours, minutes, remaining);
        }
        return String.format(Locale.getDefault(), "%dm %02ds", minutes, remaining);
    }

    private void renderLogs(List<String> lines) {
        if (binding == null) {
            return;
        }
        if (lines == null || lines.isEmpty()) {
            lastRenderedLogs = null;
            binding.logValue.setText(R.string.no_logs_yet);
            return;
        }
        int start = Math.max(0, lines.size() - MAX_RENDERED_LOG_LINES);
        StringBuilder builder = new StringBuilder();
        for (int i = start; i < lines.size(); i++) {
            if (builder.length() > 0) {
                builder.append('\n');
            }
            builder.append("• ").append(lines.get(i));
        }
        String rendered = builder.toString();
        if (rendered.equals(lastRenderedLogs)) {
            return;
        }
        lastRenderedLogs = rendered;
        binding.logValue.setText(rendered);
    }
}
