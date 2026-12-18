package org.briarproject.briar.android.ajn;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.briarproject.briar.R;
import org.briarproject.briar.api.identity.AJN_AppUserIdentity;
import org.briarproject.briar.api.identity.AJN_ChannelProfile;
import org.briarproject.briar.android.activity.ActivityComponent;
import org.briarproject.briar.android.fragment.BaseFragment;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import javax.inject.Inject;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;

import static org.briarproject.bramble.util.StringUtils.toHexString;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_ProfileFragment extends BaseFragment {

	@Inject
	ViewModelProvider.Factory viewModelFactory;

	private AJN_ProfileViewModel viewModel;

	private TextView textAuthorName;
	private TextView textChannelProfile;
	private TextView textVerificationStatus;
	private TextView textCommunityKey;
	private TextView textActivitySummary;

	public static AJN_ProfileFragment newInstance() {
		return new AJN_ProfileFragment();
	}

	@Override
	public String getUniqueTag() {
		return "AJN_ProfileFragment";
	}

	@Override
	public void injectFragment(ActivityComponent component) {
		component.inject(this);
	}

	@Nullable
	@Override
	public View onCreateView(LayoutInflater inflater, @Nullable ViewGroup container,
			@Nullable Bundle savedInstanceState) {
		View view = inflater.inflate(R.layout.fragment_ajn_profile, container, false);

		textAuthorName = view.findViewById(R.id.textAuthorName);
		textChannelProfile = view.findViewById(R.id.textChannelProfile);
		textVerificationStatus =
				view.findViewById(R.id.textVerificationStatus);
		textCommunityKey = view.findViewById(R.id.textCommunityKey);
		textActivitySummary = view.findViewById(R.id.textActivitySummary);

		return view;
	}

	@Override
	public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
		super.onViewCreated(view, savedInstanceState);

		// Inizializza il ViewModel
		viewModel = new ViewModelProvider(this, viewModelFactory).get(AJN_ProfileViewModel.class);

		// Osserva i dati caricati dal Database e aggiorna la grafica
		viewModel.getUserIdentity().observe(getViewLifecycleOwner(),
				this::updateIdentityUi);
		viewModel.getContributorForumCount().observe(getViewLifecycleOwner(),
				count -> textActivitySummary.setText(
						getString(R.string.profile_contributor_forums, count)));
	}

	private void updateIdentityUi(AJN_AppUserIdentity identity) {
		textAuthorName.setText(identity.getName());
		if (identity.getChannelProfile() == AJN_ChannelProfile.EMERGENCY_A) {
			textChannelProfile.setText(R.string.profile_emergency_a);
			textVerificationStatus.setVisibility(View.VISIBLE);
			textVerificationStatus.setText(identity.isVerifiedInPerson() ?
					R.string.profile_verified_in_person :
					R.string.profile_opportunistic_node);
			textCommunityKey.setVisibility(View.GONE);
		} else {
			textChannelProfile.setText(R.string.profile_censorship_b);
			textVerificationStatus.setVisibility(View.GONE);
			textCommunityKey.setVisibility(View.VISIBLE);
			byte[] key = identity.getCommunityPublicKey();
			textCommunityKey.setText(key == null ?
					getString(R.string.profile_community_key_missing) :
					getString(R.string.profile_community_key, toHexString(key)));
		}
	}

	@Override
	public void onStart() {
		super.onStart();
		requireActivity().setTitle("Profilo AJN");
	}
}