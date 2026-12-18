package org.briarproject.briar.android.account;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import org.briarproject.briar.R;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import javax.annotation.Nullable;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_ChannelProfileSelectionFragment extends SetupFragment {

	private static final String TAG =
			AJN_ChannelProfileSelectionFragment.class.getName();

	public static AJN_ChannelProfileSelectionFragment newInstance() {
		return new AJN_ChannelProfileSelectionFragment();
	}

	@Nullable
	@Override
	public View onCreateView(LayoutInflater inflater,
			@Nullable ViewGroup container,
			@Nullable Bundle savedInstanceState) {
		View view = inflater.inflate(R.layout.fragment_channel_profile_selection,
				container, false);
		view.findViewById(R.id.profile_emergency).setOnClickListener(this);
		view.findViewById(R.id.profile_censorship).setOnClickListener(this);
		return view;
	}

	@Override
	public String getUniqueTag() {
		return TAG;
	}

	@Override
	protected String getHelpText() {
		return getString(R.string.setup_profile_immutable_notice);
	}

	@Override
	public void onClick(View view) {
		if (view.getId() == R.id.profile_emergency) {
			viewModel.setChannelProfile(AJN_ChannelProfile.EMERGENCY_A);
		} else if (view.getId() == R.id.profile_censorship) {
			viewModel.setChannelProfile(AJN_ChannelProfile.CENSORSHIP_B);
		} else {
			throw new IllegalArgumentException("Unexpected profile selection");
		}
	}
}
