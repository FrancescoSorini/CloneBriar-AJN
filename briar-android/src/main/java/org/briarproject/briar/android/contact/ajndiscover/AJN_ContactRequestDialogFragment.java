package org.briarproject.briar.android.contact.ajndiscover;

import android.app.Dialog;
import android.os.Bundle;

import org.briarproject.briar.R;
import org.briarproject.bramble.api.identity.AJN_Role;

import javax.annotation.Nullable;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatDialogFragment;

public class AJN_ContactRequestDialogFragment extends AppCompatDialogFragment {

	public static final String TAG =
			AJN_ContactRequestDialogFragment.class.getName();
	public static final String ACCEPTED = "accepted";
	public static final String REQUEST_ID = "request_id";
	private static final String RESULT_KEY = "ajn_contact_request_result";
	private static final String ARG_ALIAS = "alias";
	private static final String ARG_MESSAGE = "message";
	private static final String ARG_ROLE = "role";

	public static AJN_ContactRequestDialogFragment newInstance(String requestId, String alias,
			String message, @Nullable AJN_Role role) {
		Bundle args = new Bundle();
		args.putString(REQUEST_ID, requestId);
		args.putString(ARG_ALIAS, alias);
		args.putString(ARG_MESSAGE, message);
		if (role != null) args.putString(ARG_ROLE, role.name());
		AJN_ContactRequestDialogFragment fragment =
				new AJN_ContactRequestDialogFragment();
		fragment.setArguments(args);
		return fragment;
	}

	@Override
	public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
		Bundle args = requireArguments();
		String role = args.getString(ARG_ROLE);
		String roleDescription = role == null
				? getString(R.string.ajn_discover_role_not_declared)
				: getString(R.string.ajn_discover_role_declared, role);
		String message = args.getString(ARG_MESSAGE, "");
		String body = getString(R.string.ajn_contact_request_body,
				roleDescription, args.getString(ARG_ALIAS,
						getString(R.string.ajn_discover_member)), message);
		return new AlertDialog.Builder(requireContext())
				.setTitle(R.string.ajn_contact_request_title)
				.setMessage(body)
				.setPositiveButton(R.string.ajn_contact_request_accept,
						(dialog, which) -> sendResult(true))
				.setNegativeButton(R.string.ajn_contact_request_reject,
						(dialog, which) -> sendResult(false))
				.create();
	}

	@Override
	public void onCancel(android.content.DialogInterface dialog) {
		super.onCancel(dialog);
		sendResult(false);
	}

	private void sendResult(boolean accepted) {
		Bundle result = new Bundle();
		result.putString(REQUEST_ID, requireArguments().getString(REQUEST_ID));
		result.putBoolean(ACCEPTED, accepted);
		getParentFragmentManager().setFragmentResult(RESULT_KEY, result);
	}
}
