package org.briarproject.briar.android.contact.ajndiscover;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.ProgressDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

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
import static org.briarproject.briar.android.util.PermissionUtils.showLocationDialog;

@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class AJN_DiscoverMembersActivity extends BriarActivity {

	private static final String REQUEST_RESULT =
			"ajn_contact_request_result";
	private static final String WIFI_MODE = "ajn_wifi_mode";
	private static final String PENDING_WIFI_PERMISSION_MODE =
			"ajn_pending_wifi_permission_mode";

	@Inject
	ViewModelProvider.Factory viewModelFactory;

	private AJN_DiscoverMembersViewModel viewModel;
	private Button discoveryButton;
	private TextView statusView;
	private TextView modeHint;
	private LinearLayout membersContainer;
	private Switch wifiDirectSwitch;
	private boolean showingRequest;
	@Nullable private Boolean pendingWifiPermissionMode;
	@Nullable
	private ProgressDialog loadingDialog;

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
		if (savedInstanceState != null) {
			if (!viewModel.isDiscoveryRunning())
				wifiDirectSwitch.setChecked(savedInstanceState.getBoolean(WIFI_MODE));
			if (savedInstanceState.containsKey(PENDING_WIFI_PERMISSION_MODE))
				pendingWifiPermissionMode =
						savedInstanceState.getBoolean(PENDING_WIFI_PERMISSION_MODE);
		}
		updateDiscoveryControls();
		viewModel.getStatus().observe(this, this::showStatus);
		viewModel.getMembers().observe(this, this::showMembers);
		viewModel.getIncomingRequest().observe(this, this::showIncomingRequest);
		viewModel.getIsLoading().observe(this, this::showLoading);
		getSupportFragmentManager().setFragmentResultListener(REQUEST_RESULT,
				this, (requestKey, result) -> {
					showingRequest = false;
					viewModel.respondToIncomingRequest(
							result.getString(AJN_ContactRequestDialogFragment.REQUEST_ID),
							result.getBoolean(AJN_ContactRequestDialogFragment.ACCEPTED));
				});
	}

	@Override
	protected void onSaveInstanceState(Bundle outState) {
		outState.putBoolean(WIFI_MODE, wifiDirectSwitch.isChecked());
		if (pendingWifiPermissionMode != null)
			outState.putBoolean(PENDING_WIFI_PERMISSION_MODE, pendingWifiPermissionMode);
		super.onSaveInstanceState(outState);
	}

	@Override
	protected void onPostResume() {
		super.onPostResume();
		showIncomingRequest(viewModel.getIncomingRequest().getValue());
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

		wifiDirectSwitch = new Switch(this);
		wifiDirectSwitch.setText(R.string.ajn_discover_use_wifi);
		wifiDirectSwitch.setChecked(viewModel.isWifiMode());
		wifiDirectSwitch.setOnCheckedChangeListener(
				(button, checked) -> updateModeHint(checked));
		content.addView(wifiDirectSwitch,
				new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		modeHint = new TextView(this);
		modeHint.setPadding(0, 0, 0, padding);
		updateModeHint(wifiDirectSwitch.isChecked());
		content.addView(modeHint, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		discoveryButton = new Button(this);
		discoveryButton.setText(R.string.ajn_discover_start);
		discoveryButton.setOnClickListener(v -> requestPermissionsAndStart());
		content.addView(discoveryButton, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

		Button logButton = new Button(this);
		logButton.setText(R.string.ajn_discover_show_logs);
		logButton.setOnClickListener(v -> showLogDialog());
		content.addView(logButton, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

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

	// The requested runtime permissions depend on the selected discovery transport.
	@SuppressLint("MissingPermission")
	private void requestPermissionsAndStart() {
		boolean wifiMode = wifiDirectSwitch.isChecked();
		if (wifiMode) {
			if (Build.VERSION.SDK_INT >= 33) {
				launchPermissionRequest(true, new String[] {
						Manifest.permission.NEARBY_WIFI_DEVICES
				});
			} else if (Build.VERSION.SDK_INT >= 23) {
				launchPermissionRequest(true, new String[] {
						Manifest.permission.ACCESS_FINE_LOCATION
				});
			} else {
				viewModel.startWifiDiscovery();
			}
			return;
		}
		if (Build.VERSION.SDK_INT >= 31) {
			launchPermissionRequest(false, new String[] {
					Manifest.permission.BLUETOOTH_SCAN,
					Manifest.permission.BLUETOOTH_ADVERTISE,
					Manifest.permission.BLUETOOTH_CONNECT
			});
		} else if (Build.VERSION.SDK_INT >= 23 &&
				checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
						!= PERMISSION_GRANTED) {
			launchPermissionRequest(false, new String[] {
					Manifest.permission.ACCESS_FINE_LOCATION
			});
		} else {
			viewModel.startDiscovery();
		}
	}

	private void launchPermissionRequest(boolean wifiMode, String[] permissions) {
		pendingWifiPermissionMode = wifiMode;
		updateDiscoveryControls();
		permissionLauncher.launch(permissions);
	}

	// hasAllRequiredPermissions() validates the selected transport before dispatch.
	@SuppressLint("MissingPermission")
	private void onPermissionsResult(Map<String, Boolean> result) {
		Boolean requestedWifiMode = pendingWifiPermissionMode;
		pendingWifiPermissionMode = null;
		updateDiscoveryControls();
		if (requestedWifiMode == null) return;

		boolean granted = true;
		for (Boolean value : result.values()) granted &= Boolean.TRUE.equals(value);
		if (granted && hasAllRequiredPermissions(requestedWifiMode)) {
			if (requestedWifiMode) viewModel.startWifiDiscovery();
			else viewModel.startDiscovery();
		} else {
			showStatus(getString(requestedWifiMode
					? R.string.ajn_discover_permission_denied_wifi
					: R.string.ajn_discover_permission_denied_ble));
		}
	}

	private boolean hasAllRequiredPermissions(boolean wifiMode) {
		if (wifiMode) {
			if (Build.VERSION.SDK_INT >= 33)
				return checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES)
						== PERMISSION_GRANTED;
			return Build.VERSION.SDK_INT < 23
					|| checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
					== PERMISSION_GRANTED;
		}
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
		if (status.equals(getString(R.string.ajn_discover_location_disabled)))
			showLocationDialog(this, R.string.ajn_discover_location_settings_body);
		updateDiscoveryControls();
	}

	private void updateDiscoveryControls() {
		boolean active = viewModel.isDiscoveryRunning();
		boolean permissionPending = pendingWifiPermissionMode != null;
		wifiDirectSwitch.setEnabled(!active && !permissionPending);
		discoveryButton.setEnabled(!permissionPending);
		discoveryButton.setText(active ? R.string.ajn_discover_stop
				: R.string.ajn_discover_start);
		discoveryButton.setOnClickListener(v -> {
			if (viewModel.isDiscoveryRunning()) viewModel.stopDiscovery();
			else requestPermissionsAndStart();
		});
	}

	private void updateModeHint(boolean wifiMode) {
		modeHint.setText(wifiMode ? R.string.ajn_discover_wifi_mode_help
				: R.string.ajn_discover_ble_mode_help);
	}

	private void showLoading(@Nullable Boolean loading) {
		if (Boolean.TRUE.equals(loading)) {
			if (loadingDialog == null) {
				loadingDialog = new ProgressDialog(this);
				loadingDialog.setCancelable(false);
			}
			loadingDialog.setMessage(getString(viewModel.isWifiMode()
					? R.string.ajn_discover_connecting_wifi
					: R.string.ajn_discover_connecting));
			if (!loadingDialog.isShowing() && !isFinishing()) {
				loadingDialog.show();
			}
		} else {
			if (loadingDialog != null && loadingDialog.isShowing()) {
				loadingDialog.dismiss();
			}
		}
	}

	private void showLogDialog() {
		List<String> logs = viewModel.getLogs().getValue();
		StringBuilder logText = new StringBuilder();
		if (logs != null && !logs.isEmpty()) {
			for (String line : logs) {
				logText.append(line).append("\n");
			}
		} else {
			logText.append("Nessun log registrato per questa sessione.");
		}

		ScrollView scrollView = new ScrollView(this);
		TextView tv = new TextView(this);
		int padding = (int) (12 * getResources().getDisplayMetrics().density);
		tv.setPadding(padding, padding, padding, padding);
		tv.setText(logText.toString());
		tv.setTextSize(11);
		tv.setTypeface(Typeface.MONOSPACE);
		scrollView.addView(tv);

		new androidx.appcompat.app.AlertDialog.Builder(this)
				.setTitle(R.string.ajn_discover_logs_title)
				.setView(scrollView)
				.setPositiveButton(android.R.string.ok, null)
				.setNeutralButton(R.string.ajn_discover_copy_logs, (dialog, which) -> {
					ClipboardManager clipboard =
							(ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
					if (clipboard != null) {
						ClipData clip = ClipData.newPlainText("AJN Logs", logText.toString());
						clipboard.setPrimaryClip(clip);
						Toast.makeText(this, R.string.ajn_discover_logs_copied,
								Toast.LENGTH_SHORT).show();
					}
				})
				.setNegativeButton("Pulisci Log", (dialog, which) -> viewModel.clearLogs())
				.show();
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
			String name = member.getName();
			if (name.isEmpty() || name.equalsIgnoreCase(member.getAddress()))
				name = getString(R.string.ajn_discover_member);
			identity.setText(name + "\n"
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
		if (getSupportFragmentManager().isStateSaved()) return;
		AJN_ContactRequestDialogFragment existing =
				(AJN_ContactRequestDialogFragment) getSupportFragmentManager()
						.findFragmentByTag(AJN_ContactRequestDialogFragment.TAG);
		if (request == null) {
			if (existing != null) existing.dismiss();
			showingRequest = false;
			return;
		}
		if (existing != null) {
			String existingId = existing.requireArguments()
					.getString(AJN_ContactRequestDialogFragment.REQUEST_ID);
			if (request.getId().equals(existingId)) return;
			existing.dismiss();
			showingRequest = false;
		}
		if (showingRequest) return;
		showingRequest = true;
		AJN_ContactRequestDialogFragment.newInstance(
				request.getId(), request.getAlias(), request.getMessage(), request.getRole())
				.show(getSupportFragmentManager(),
						AJN_ContactRequestDialogFragment.TAG);
	}
}
