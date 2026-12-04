package org.briarproject.briar.android.contact.ajndiscover;

import android.Manifest;
import android.os.Build;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.briarproject.briar.R;
import org.briarproject.briar.android.activity.ActivityComponent;
import org.briarproject.briar.android.activity.BriarActivity;
import org.briarproject.briar.android.contact.ajndiscover.AJN_DiscoverMembersViewModel.DiscoveredMember;
import org.briarproject.briar.android.contact.ajndiscover.AJN_DiscoverMembersViewModel.IncomingRequest;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.util.List;
import java.util.Map;

import javax.inject.Inject;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.lifecycle.ViewModelProvider;

import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.view.Gravity.CENTER_VERTICAL;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_DiscoverMembersActivity extends BriarActivity {

	private static final String REQUEST_RESULT =
			"ajn_contact_request_result";

	@Inject
	ViewModelProvider.Factory viewModelFactory;

	private AJN_DiscoverMembersViewModel viewModel;
	private Button discoveryButton;
	private TextView statusView;
	private LinearLayout membersContainer;
	private boolean showingRequest;

	private final ActivityResultLauncher<String[]> permissionLauncher =
			registerForActivityResult(new RequestMultiplePermissions(),
					this::onPermissionsResult);

	@Override
	public void injectActivity(ActivityComponent component) {
		component.inject(this);
		viewModel = new ViewModelProvider(this, viewModelFactory)
				.get(AJN_DiscoverMembersViewModel.class);
	}

	@Override
	public void onCreate(@Nullable Bundle savedInstanceState) {
		super.onCreate(savedInstanceState);
		setTitle(R.string.ajn_discover_title);
		setContentView(createContent());
		viewModel.getStatus().observe(this, this::showStatus);
		viewModel.getMembers().observe(this, this::showMembers);
		viewModel.getIncomingRequest().observe(this, this::showIncomingRequest);
		getSupportFragmentManager().setFragmentResultListener(REQUEST_RESULT,
				this, (requestKey, result) -> {
					showingRequest = false;
					viewModel.respondToIncomingRequest(
							result.getBoolean(AJN_ContactRequestDialogFragment.ACCEPTED));
				});
	}

	@Override
	public boolean onOptionsItemSelected(MenuItem item) {
		if (item.getItemId() == android.R.id.home) {
			onBackPressed();
			return true;
		}
		return super.onOptionsItemSelected(item);
	}

	private View createContent() {
		LinearLayout root = new LinearLayout(this);
		root.setOrientation(LinearLayout.VERTICAL);
		root.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

		Toolbar toolbar = new Toolbar(this);
		toolbar.setTitle(R.string.ajn_discover_title);
		toolbar.setNavigationOnClickListener(v -> onBackPressed());
		root.addView(toolbar, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
		setSupportActionBar(toolbar);
		if (getSupportActionBar() != null) {
			getSupportActionBar().setDisplayHomeAsUpEnabled(true);
			getSupportActionBar().setDisplayShowTitleEnabled(true);
		}

		ScrollView scroll = new ScrollView(this);
		LinearLayout content = new LinearLayout(this);
		content.setOrientation(LinearLayout.VERTICAL);
		int padding = (int) (16 * getResources().getDisplayMetrics().density);
		content.setPadding(padding, padding, padding, padding);

		TextView explanation = new TextView(this);
		explanation.setText(R.string.ajn_discover_intro);
		content.addView(explanation, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		discoveryButton = new Button(this);
		discoveryButton.setText(R.string.ajn_discover_start);
		discoveryButton.setOnClickListener(v -> requestPermissionsAndStart());
		content.addView(discoveryButton, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		statusView = new TextView(this);
		statusView.setPadding(0, padding, 0, padding);
		content.addView(statusView, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		TextView heading = new TextView(this);
		heading.setText(R.string.ajn_discover_members);
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
			heading.setTextAppearance(android.R.style.TextAppearance_Medium);
		}
		content.addView(heading, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		membersContainer = new LinearLayout(this);
		membersContainer.setOrientation(LinearLayout.VERTICAL);
		content.addView(membersContainer, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		scroll.addView(content);
		root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
		return root;
	}

	private void requestPermissionsAndStart() {
		if (Build.VERSION.SDK_INT >= 31) {
			permissionLauncher.launch(new String[] {
					Manifest.permission.BLUETOOTH_SCAN,
					Manifest.permission.BLUETOOTH_ADVERTISE,
					Manifest.permission.BLUETOOTH_CONNECT
			});
		} else if (Build.VERSION.SDK_INT >= 23 &&
				checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
						!= PERMISSION_GRANTED) {
			permissionLauncher.launch(new String[] {
					Manifest.permission.ACCESS_FINE_LOCATION
			});
		} else {
			viewModel.startDiscovery();
		}
	}

	private void onPermissionsResult(Map<String, Boolean> result) {
		boolean granted = true;
		for (Boolean value : result.values()) granted &= Boolean.TRUE.equals(value);
		if (granted && hasAllRequiredPermissions()) viewModel.startDiscovery();
		else showStatus(getString(R.string.ajn_discover_permission_denied));
	}

	private boolean hasAllRequiredPermissions() {
		if (Build.VERSION.SDK_INT >= 31) {
			return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
					== PERMISSION_GRANTED
					&& checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
					== PERMISSION_GRANTED
					&& checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
					== PERMISSION_GRANTED;
		}
		return Build.VERSION.SDK_INT < 23
				|| checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
				== PERMISSION_GRANTED;
	}

	private void showStatus(String status) {
		statusView.setText(status);
		boolean active = viewModel.isDiscoveryRunning();
		discoveryButton.setText(active ? R.string.ajn_discover_stop
				: R.string.ajn_discover_start);
		discoveryButton.setOnClickListener(v -> {
			if (viewModel.isDiscoveryRunning()) viewModel.stopDiscovery();
			else requestPermissionsAndStart();
		});
	}

	private void showMembers(@Nullable List<DiscoveredMember> members) {
		this.membersContainer.removeAllViews();
		if (members == null || members.isEmpty()) {
			TextView empty = new TextView(this);
			empty.setText(R.string.ajn_discover_no_members);
			this.membersContainer.addView(empty);
			return;
		}
		for (DiscoveredMember member : members) {
			LinearLayout row = new LinearLayout(this);
			row.setGravity(CENTER_VERTICAL);
			row.setOrientation(LinearLayout.HORIZONTAL);
			TextView identity = new TextView(this);
			identity.setText(getString(R.string.ajn_discover_member) + "\n"
					+ (member.getRole() == null
					? getString(R.string.ajn_discover_role_unknown)
					: getString(R.string.ajn_discover_role_declared,
					member.getRole().name())));
			row.addView(identity, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1));
			Button request = new Button(this);
			request.setText(R.string.ajn_discover_request);
			request.setOnClickListener(v -> viewModel.sendContactRequest(member));
			row.addView(request, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
			this.membersContainer.addView(row,
					new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
		}
	}

	private void showIncomingRequest(@Nullable IncomingRequest request) {
		if (request == null || showingRequest ||
				getSupportFragmentManager().isStateSaved()) return;
		showingRequest = true;
		AJN_ContactRequestDialogFragment.newInstance(
				request.getAlias(), request.getMessage(), request.getRole())
				.show(getSupportFragmentManager(),
						AJN_ContactRequestDialogFragment.TAG);
	}
}
