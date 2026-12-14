package org.briarproject.briar.android.contact.ajndiscover;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pManager;

import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_EphemeralTokenGenerator;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_KeyAgreementBridge;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectDiscoveryEngine;
import org.briarproject.bramble.test.BrambleMockTestCase;
import org.briarproject.bramble.test.ImmediateExecutor;
import org.briarproject.briar.R;
import org.briarproject.briar.android.contact.ajndiscover.AJN_DiscoverMembersViewModel.DiscoveredMember;
import org.briarproject.briar.api.identity.AJN_ScoreManager;
import org.jmock.Expectations;
import org.jmock.imposters.ByteBuddyClassImposteriser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;
import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import static android.Manifest.permission.BLUETOOTH_CONNECT;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.Manifest.permission.NEARBY_WIFI_DEVICES;
import static android.content.pm.PackageManager.PERMISSION_DENIED;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.os.Looper.getMainLooper;
import static org.briarproject.briar.android.viewmodel.LiveDataTestUtil.getOrAwaitValue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class AJN_DiscoverMembersViewModelTest extends BrambleMockTestCase {

	@Rule
	public final InstantTaskExecutorRule testRule = new InstantTaskExecutorRule();

	private final Application app;
	private final AJN_BrambleBLEDiscoveryEngine discoveryEngine;
	private final AJN_WifiDirectDiscoveryEngine wifiDiscoveryEngine;
	private final AJN_EphemeralTokenGenerator tokenGenerator;
	private final AJN_RoleProofManager roleProofManager;
	private final AJN_KeyAgreementBridge keyAgreementBridge;
	private final CryptoComponent crypto;
	private final IdentityManager identityManager;
	private final AJN_ScoreManager scoreManager;

	public AJN_DiscoverMembersViewModelTest() {
		context.setImposteriser(ByteBuddyClassImposteriser.INSTANCE);
		app = context.mock(Application.class);
		discoveryEngine = context.mock(AJN_BrambleBLEDiscoveryEngine.class);
		wifiDiscoveryEngine = context.mock(AJN_WifiDirectDiscoveryEngine.class);
		tokenGenerator = context.mock(AJN_EphemeralTokenGenerator.class);
		roleProofManager = context.mock(AJN_RoleProofManager.class);
		keyAgreementBridge = context.mock(AJN_KeyAgreementBridge.class);
		crypto = context.mock(CryptoComponent.class);
		identityManager = context.mock(IdentityManager.class);
		scoreManager = context.mock(AJN_ScoreManager.class);
	}

	@Test
	public void testInitialStateIsIdle() throws Exception {
		// Verifica che lo stato iniziale del ViewModel sia IDLE, non attivo e con lista membri vuota
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
		}});

		AJN_DiscoverMembersViewModel viewModel = createViewModel();

		assertFalse(viewModel.isDiscoveryRunning());
		assertEquals("Idle", getOrAwaitValue(viewModel.getStatus()));
		List<DiscoveredMember> members = getOrAwaitValue(viewModel.getMembers());
		assertNotNull(members);
		assertTrue(members.isEmpty());
	}

	@Test
	public void testStopDiscoveryUpdatesStatus() throws Exception {
		// Verifica che l'interruzione manuale della discovery fermi l'engine e aggiorni il testo di stato
		context.checking(new Expectations() {{
			allowing(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).getString(R.string.ajn_discover_stopped);
			will(returnValue("Discovery stopped"));
			oneOf(discoveryEngine).stop();
		}});

		AJN_DiscoverMembersViewModel viewModel = createViewModel();
		viewModel.stopDiscovery();

		assertFalse(viewModel.isDiscoveryRunning());
		assertEquals("Discovery stopped", getOrAwaitValue(viewModel.getStatus()));
	}

	// Verifica che il permesso Connect negato impedisca l'avvio su Android 12.
	@Test
	@Config(sdk = 31)
	public void testStartDiscoveryWithConnectPermissionDenied() throws Exception {
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).checkPermission(BLUETOOTH_CONNECT,
					android.os.Process.myPid(), android.os.Process.myUid());
			will(returnValue(PERMISSION_DENIED));
			oneOf(app).getString(R.string.ajn_discover_permission_denied);
			will(returnValue("Permission denied"));
		}});

		AJN_DiscoverMembersViewModel viewModel = createViewModel();
		viewModel.startDiscovery();

		assertFalse(viewModel.isDiscoveryRunning());
		assertEquals("Permission denied", getOrAwaitValue(viewModel.getStatus()));
		assertTrue(getOrAwaitValue(viewModel.getMembers()).isEmpty());
	}

	@Test
	@Config(sdk = 31)
	public void testWifiDiscoveryRequiresFineLocationOnAndroid12() throws Exception {
		assertWifiPermissionDenied(ACCESS_FINE_LOCATION);
	}

	@Test
	public void testWifiPermissionChangesOnAndroid13() {
		assertEquals(ACCESS_FINE_LOCATION,
				AJN_DiscoverMembersViewModel.wifiPermissionForSdk(32));
		assertEquals(NEARBY_WIFI_DEVICES,
				AJN_DiscoverMembersViewModel.wifiPermissionForSdk(33));
	}

	@Test
	public void testWifiServerRejectsInvalidOrLoopbackInterface() throws Exception {
		assertThrows(IOException.class,
				() -> AJN_DiscoverMembersViewModel.getWifiGroupAddress(null));
		NetworkInterface loopback = NetworkInterface.getByInetAddress(
				InetAddress.getByName("127.0.0.1"));
		assertNotNull(loopback);
		assertThrows(IOException.class,
				() -> AJN_DiscoverMembersViewModel.getWifiGroupAddress(loopback.getName()));
	}

	private void assertWifiPermissionDenied(String permission) throws Exception {
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).checkPermission(permission,
					android.os.Process.myPid(), android.os.Process.myUid());
			will(returnValue(PERMISSION_DENIED));
			oneOf(app).getString(R.string.ajn_discover_permission_denied);
			will(returnValue("Permission denied"));
		}});
		AJN_DiscoverMembersViewModel viewModel = createViewModel();
		viewModel.startWifiDiscovery();
		assertFalse(viewModel.isDiscoveryRunning());
		assertEquals("Permission denied", getOrAwaitValue(viewModel.getStatus()));
	}

	@Test
	public void testWifiDiscoveryStopsAtSessionTimeout() throws Exception {
		WifiManager wifi = mock(WifiManager.class);
		WifiP2pManager manager = mock(WifiP2pManager.class);
		WifiP2pManager.Channel channel = mock(WifiP2pManager.Channel.class);
		when(wifi.isWifiEnabled()).thenReturn(true);
		when(manager.initialize(app, getMainLooper(), null)).thenReturn(channel);
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).checkPermission(ACCESS_FINE_LOCATION,
					android.os.Process.myPid(), android.os.Process.myUid());
			will(returnValue(PERMISSION_GRANTED));
			oneOf(app).getSystemService(Context.WIFI_SERVICE);
			will(returnValue(wifi));
			oneOf(app).getSystemService(Context.WIFI_P2P_SERVICE);
			will(returnValue(manager));
			oneOf(app).getMainLooper();
			will(returnValue(getMainLooper()));
			oneOf(app).getString(R.string.ajn_discover_starting);
			will(returnValue("Starting"));
			oneOf(app).registerReceiver(with(any(BroadcastReceiver.class)),
					with(any(IntentFilter.class)));
			will(returnValue(null));
			oneOf(app).getString(R.string.ajn_discover_session_ended);
			will(returnValue("Session ended"));
			oneOf(wifiDiscoveryEngine).stopDiscovery();
			oneOf(app).unregisterReceiver(with(any(BroadcastReceiver.class)));
		}});
		AtomicInteger scheduledTasks = new AtomicInteger();
		AJN_DiscoverMembersViewModel viewModel =
				createViewModel(command -> scheduledTasks.incrementAndGet());
		viewModel.startWifiDiscovery();
		ArgumentCaptor<WifiP2pManager.GroupInfoListener> groupCallback =
				ArgumentCaptor.forClass(WifiP2pManager.GroupInfoListener.class);
		verify(manager).requestGroupInfo(org.mockito.Mockito.eq(channel),
				groupCallback.capture());
		assertTrue(viewModel.isDiscoveryRunning());
		shadowOf(getMainLooper()).idleFor(299_999, TimeUnit.MILLISECONDS);
		assertTrue(viewModel.isDiscoveryRunning());
		shadowOf(getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS);
		assertFalse(viewModel.isDiscoveryRunning());
		assertEquals("Session ended", getOrAwaitValue(viewModel.getStatus()));
		groupCallback.getValue().onGroupInfoAvailable(null);
		assertEquals(0, scheduledTasks.get());
	}

	// Verifica che il Bluetooth disattivato impedisca l'avvio della discovery.
	@Test
	public void testStartDiscoveryWithBluetoothDisabled() throws Exception {
		BluetoothAdapter adapter = mock(BluetoothAdapter.class);
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).getString(R.string.ajn_discover_bluetooth_off);
			will(returnValue("Bluetooth off"));
		}});

		try (MockedStatic<BluetoothAdapter> bluetooth = mockStatic(BluetoothAdapter.class)) {
			bluetooth.when(BluetoothAdapter::getDefaultAdapter).thenReturn(adapter);
			AJN_DiscoverMembersViewModel viewModel = createViewModel();
			viewModel.startDiscovery();
			assertFalse(viewModel.isDiscoveryRunning());
			assertEquals("Bluetooth off", getOrAwaitValue(viewModel.getStatus()));
		}
	}

	// Verifica che una richiesta non parta se la discovery non e attiva.
	@Test
	public void testRequestRequiresActiveDiscovery() throws Exception {
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).getString(R.string.ajn_discover_start_before_request);
			will(returnValue("Start discovery first"));
		}});

		AJN_DiscoverMembersViewModel viewModel = createViewModel();
		viewModel.sendContactRequest(mock(DiscoveredMember.class));

		assertFalse(viewModel.isDiscoveryRunning());
		assertEquals("Start discovery first", getOrAwaitValue(viewModel.getStatus()));
	}

	// Verifica il timer di cinque minuti senza eseguire le operazioni Bluetooth I/O.
	@Test
	public void testDiscoveryStopsAtSessionTimeout() throws Exception {
		BluetoothAdapter adapter = mock(BluetoothAdapter.class);
		when(adapter.isEnabled()).thenReturn(true);
		when(adapter.getBluetoothLeScanner()).thenReturn(mock(BluetoothLeScanner.class));
		when(adapter.getBluetoothLeAdvertiser())
				.thenReturn(mock(BluetoothLeAdvertiser.class));
		context.checking(new Expectations() {{
			oneOf(app).getString(R.string.ajn_discover_idle);
			will(returnValue("Idle"));
			oneOf(app).getString(R.string.ajn_discover_starting);
			will(returnValue("Starting"));
			oneOf(app).getString(R.string.ajn_discover_session_ended);
			will(returnValue("Session ended"));
			oneOf(discoveryEngine).stop();
		}});

		try (MockedStatic<BluetoothAdapter> bluetooth = mockStatic(BluetoothAdapter.class)) {
			bluetooth.when(BluetoothAdapter::getDefaultAdapter).thenReturn(adapter);
			AJN_DiscoverMembersViewModel viewModel = createViewModel(command -> { });
			viewModel.startDiscovery();
			assertTrue(viewModel.isDiscoveryRunning());
			assertEquals("Starting", getOrAwaitValue(viewModel.getStatus()));

			shadowOf(getMainLooper()).idleFor(299_999, TimeUnit.MILLISECONDS);
			assertTrue(viewModel.isDiscoveryRunning());
			shadowOf(getMainLooper()).idleFor(1, TimeUnit.MILLISECONDS);
			assertFalse(viewModel.isDiscoveryRunning());
			assertEquals("Session ended", getOrAwaitValue(viewModel.getStatus()));
		}
	}

	private AJN_DiscoverMembersViewModel createViewModel() {
		return createViewModel(new ImmediateExecutor());
	}

	private AJN_DiscoverMembersViewModel createViewModel(Executor executor) {
		return new AJN_DiscoverMembersViewModel(
				app,
				executor,
				discoveryEngine,
				wifiDiscoveryEngine,
				tokenGenerator,
				roleProofManager,
				keyAgreementBridge,
				crypto,
				identityManager,
				scoreManager
		);
	}
}
