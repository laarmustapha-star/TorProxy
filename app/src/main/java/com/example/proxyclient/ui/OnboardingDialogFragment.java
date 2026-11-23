package com.example.proxyclient.ui;

import android.app.Dialog;
import android.os.Bundle;
import android.view.LayoutInflater;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;

import com.example.proxyclient.R;
import com.example.proxyclient.data.SettingsRepository;
import com.example.proxyclient.databinding.DialogOnboardingV6Binding;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class OnboardingDialogFragment extends DialogFragment {

    private DialogOnboardingV6Binding binding;
    private int pageIndex = 0;

    private final int[] titles = new int[]{
            R.string.onboarding_title_one,
            R.string.onboarding_title_two,
            R.string.onboarding_title_three
    };
    private final int[] bodies = new int[]{
            R.string.onboarding_body_one,
            R.string.onboarding_body_two,
            R.string.onboarding_body_three
    };

    public interface Host {
        void onOnboardingFinished();
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        binding = DialogOnboardingV6Binding.inflate(LayoutInflater.from(requireContext()));
        render();
        binding.backButton.setOnClickListener(v -> {
            if (pageIndex > 0) {
                pageIndex--;
                render();
            }
        });
        binding.nextButton.setOnClickListener(v -> {
            if (pageIndex < titles.length - 1) {
                pageIndex++;
                render();
                return;
            }
            new SettingsRepository(requireContext()).markOnboardingComplete();
            if (getActivity() instanceof Host) {
                ((Host) getActivity()).onOnboardingFinished();
            }
            dismissAllowingStateLoss();
        });
        binding.skipButton.setOnClickListener(v -> {
            new SettingsRepository(requireContext()).markOnboardingComplete();
            if (getActivity() instanceof Host) {
                ((Host) getActivity()).onOnboardingFinished();
            }
            dismissAllowingStateLoss();
        });

        return new MaterialAlertDialogBuilder(requireContext())
                .setView(binding.getRoot())
                .create();
    }

    private void render() {
        if (binding == null) {
            return;
        }
        binding.titleView.setText(titles[pageIndex]);
        binding.bodyView.setText(bodies[pageIndex]);
        binding.stepView.setText(getString(R.string.onboarding_step, pageIndex + 1, titles.length));
        binding.backButton.setEnabled(pageIndex > 0);
        binding.nextButton.setText(pageIndex == titles.length - 1 ? R.string.got_it : R.string.next);
    }
}
