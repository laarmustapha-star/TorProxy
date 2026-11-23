package com.example.proxyclient.ui;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.ViewModelProvider;

import com.example.proxyclient.R;
import com.example.proxyclient.databinding.DialogDiagnosticsV6Binding;
import com.example.proxyclient.util.DiagnosticsRunner;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class DiagnosticsDialogFragment extends DialogFragment {

    private DialogDiagnosticsV6Binding binding;
    private MainViewModel viewModel;

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogDiagnosticsV6Binding.inflate(LayoutInflater.from(requireContext()));
        viewModel = new ViewModelProvider(requireActivity()).get(MainViewModel.class);
        binding.progressBar.setVisibility(View.VISIBLE);
        binding.summaryView.setText(R.string.running_diagnostics);
        binding.detailsView.setText("");
        viewModel.runDiagnostics(new MainViewModel.OperationCallback<DiagnosticsRunner.Report>() {
            @Override
            public void onSuccess(DiagnosticsRunner.Report value) {
                if (binding == null) {
                    return;
                }
                binding.progressBar.setVisibility(View.GONE);
                binding.summaryView.setText(value.summary);
                StringBuilder builder = new StringBuilder();
                for (DiagnosticsRunner.Check check : value.checks) {
                    if (builder.length() > 0) {
                        builder.append("\n\n");
                    }
                    builder.append(symbolFor(check.level))
                            .append(' ')
                            .append(check.title)
                            .append("\n")
                            .append(check.detail);
                    if (check.action != null && !check.action.trim().isEmpty()) {
                        builder.append("\nNext: ").append(check.action);
                    }
                }
                binding.detailsView.setText(builder.toString());
            }

            @Override
            public void onError(String message) {
                if (binding == null) {
                    return;
                }
                binding.progressBar.setVisibility(View.GONE);
                binding.summaryView.setText(message);
            }
        });

        return new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.diagnostics)
                .setView(binding.getRoot())
                .setPositiveButton(android.R.string.ok, null)
                .create();
    }

    private String symbolFor(DiagnosticsRunner.Level level) {
        switch (level) {
            case PASS:
                return "✓";
            case WARN:
                return "!";
            case FAIL:
            default:
                return "✕";
        }
    }
}
