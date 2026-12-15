package org.briarproject.briar.android.contact.ajndiscover;

import android.annotation.SuppressLint;
import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Handler;
import android.os.Looper;

import org.briarproject.bramble.plugin.ajndiscovery.DiscoveredPeer;
import org.briarproject.bramble.plugin.ajndiscovery.AJN_TransportSession;

import org.briarproject.bramble.api.contact.Contact;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.bramble.api.lifecycle.IoExecutor;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_EphemeralTokenGenerator;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_GattTransport;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_KeyAgreementBridge;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus;
import org.briarproject.bramble.plugin.wifidirect.ajndiscovery.AJN_WifiDirectTransport;
import org.briarproject.bramble.plugin.ajndiscovery.AJN_UserDiscoveryEngine;
import org.briarproject.briar.R;
import org.briarproject.briar.api.identity.AJN_ScoreManager;
import org.briarproject.nullsafety.NotNullByDefault;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Named;

import androidx.annotation.RequiresPermission;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import static android.Manifest.permission.BLUETOOTH_CONNECT;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.Manifest.permission.NEARBY_WIFI_DEVICES;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.os.Build.VERSION.SDK_INT;
import static android.os.Build.VERSION_CODES.O_MR1;
import static org.briarproject.bramble.util.AndroidUtils.registerReceiver;
import static org.briarproject.briar.android.util.PermissionUtils.isLocationEnabledForWiFiDirect;

@NotNullByDefault
public class AJN_DiscoverMembersViewModel extends ViewModel {

	private static final long SESSION_DURATION_MS = TimeUnit.MINUTES.toMillis(5);
	private static final long INCOMING_REQUEST_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(2);
	private static final String TOKEN_KEY_LABEL =
			"org.briarproject.ajn.BLE_TOKEN_KEY";

	private final Application app;
	private final Executor ioExecutor;
	private final AJN_UserDiscoveryEngine bleDiscoveryEngine;
	private final AJN_UserDiscoveryEngine wifiDiscoveryEngine;
	private final AJN_EphemeralTokenGenerator tokenGenerator;
	private final AJN_RoleProofManager roleProofManager;
	private final AJN_KeyAgreementBridge keyAgreementBridge;
	private final CryptoComponent crypto;
	private final IdentityManager identityManager;
	private final AJN_ScoreManager scoreManager;
	private final Handler mainHandler = new Handler(Looper.getMainLooper());
	private final MutableLiveData<String> status = new MutableLiveData<>();
	private final MutableLiveData<List<DiscoveredMember>> members =
			new MutableLiveData<>(Collections.emptyList());
	private final MutableLiveData<IncomingRequest> incomingRequest =
			new MutableLiveData<>();
	private final MutableLiveData<Boolean> isLoading = new MutableLiveData<>(false);
	private final MutableLiveData<List<String>> logs =
			new MutableLiveData<>(Collections.emptyList());
	private final List<String> logList = new ArrayList<>();
	private final Object membersLock = new Object();
	private final Map<String, DiscoveredMember> discoveredMembers =
			new LinkedHashMap<>();
	private final AtomicBoolean connectionBusy = new AtomicBoolean();
	private final Object sessionLock = new Object();
	private long sessionGeneration;

	@Nullable
	private AJN_GattTransport.Server gattServer;
	@Nullable
	private AJN_TransportSession activeSession;
	@Nullable
	private PendingDecision pendingDecision;
	private volatile boolean running;
	private volatile boolean wifiMode;
	@Nullable private WifiP2pManager wifiP2pManager;
	// Owned by one Wi-Fi discovery session; released when that session stops.
	@Nullable private WifiP2pManager.Channel wifiChannel;
	@Nullable private BroadcastReceiver wifiReceiver;
	@Nullable private AJN_WifiDirectTransport.Server wifiServer;
	@Nullable private DiscoveredMember wifiPendingMember;
	private boolean wifiGroupHandled;
	private boolean wifiGroupFormedBySession;
	private boolean wifiIsGroupOwner;
	private boolean wifiTransportConnected;
	private long wifiConnectAttempt;
	private long wifiGroupGeneration;

	private final Runnable stopSession;

	@Inject
	AJN_DiscoverMembersViewModel(
			Application app,
			@IoExecutor Executor ioExecutor,
			@Named("ajn_ble_discovery") AJN_UserDiscoveryEngine bleDiscoveryEngine,
			@Named("ajn_wifi_direct_discovery") AJN_UserDiscoveryEngine wifiDiscoveryEngine,
			AJN_EphemeralTokenGenerator tokenGenerator,
			AJN_RoleProofManager roleProofManager,
			AJN_KeyAgreementBridge keyAgreementBridge,
			CryptoComponent crypto,
			IdentityManager identityManager,
			AJN_ScoreManager scoreManager) {
		this.app = app;
		this.ioExecutor = ioExecutor;
		this.bleDiscoveryEngine = bleDiscoveryEngine;
		this.wifiDiscoveryEngine = wifiDiscoveryEngine;
		this.tokenGenerator = tokenGenerator;
		this.roleProofManager = roleProofManager;
		this.keyAgreementBridge = keyAgreementBridge;
		this.crypto = crypto;
		this.identityManager = identityManager;
		this.scoreManager = scoreManager;
		status.setValue(app.getString(R.string.ajn_discover_idle));
		stopSession = () ->
				stopDiscovery(app.getString(R.string.ajn_discover_session_ended));
	}

	public LiveData<String> getStatus() {
		return status;
	}

	public LiveData<List<DiscoveredMember>> getMembers() {
		return members;
	}

	public LiveData<IncomingRequest> getIncomingRequest() {
		return incomingRequest;
	}

	public LiveData<Boolean> getIsLoading() {
		return isLoading;
	}

	public LiveData<List<String>> getLogs() {
		return logs;
	}

	public void clearLogs() {
		synchronized (logList) {
			logList.clear();
			logs.postValue(Collections.emptyList());
		}
	}

	private void log(String message) {
		String timestamp = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date());
		String entry = "[" + timestamp + "] " + message;
		synchronized (logList) {
			logList.add(entry);
			logs.postValue(new ArrayList<>(logList));
		}
	}

	public boolean isDiscoveryRunning() {
		return running;
	}

	public boolean isWifiMode() {
		return wifiMode;
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	public void startDiscovery() {
		if (running) return;
		wifiMode = false;
		if (!hasConnectPermission()) {
			status.setValue(app.getString(R.string.ajn_discover_permission_denied_ble));
			return;
		}
		BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
		if (adapter == null || !adapter.isEnabled()) {
			status.setValue(app.getString(R.string.ajn_discover_bluetooth_off));
			return;
		}
		if (adapter.getBluetoothLeScanner() == null ||
				adapter.getBluetoothLeAdvertiser() == null) {
			status.setValue(app.getString(R.string.ajn_discover_ble_unsupported));
			return;
		}
		final long generation;
		synchronized (sessionLock) {
			if (running) return;
			running = true;
			generation = ++sessionGeneration;
			mainHandler.removeCallbacks(stopSession);
			mainHandler.postDelayed(stopSession, SESSION_DURATION_MS);
		}
		synchronized (membersLock) {
			discoveredMembers.clear();
		}
		members.setValue(Collections.emptyList());
		status.setValue(app.getString(R.string.ajn_discover_starting_ble));

		ioExecutor.execute(() -> {
			try {
				LocalAuthor localAuthor = identityManager.getLocalAuthor();
				byte[] keyBytes = crypto.hash(TOKEN_KEY_LABEL,
						localAuthor.getPrivateKey().getEncoded());
				SecretKey tokenKey = new SecretKey(keyBytes);
				startIncomingListener(generation);
				synchronized (sessionLock) {
					if (!isCurrentSession(generation)) return;
					bleDiscoveryEngine.startAdvertising(
							tokenGenerator.generateCurrentToken(tokenKey),
							new AJN_UserDiscoveryEngine.AdvertisingResult() {
								@Override
								public void onStarted() {
									if (isCurrentSession(generation)) {
										log("Advertising BLE avviato");
										postStatus(app.getString(
												R.string.ajn_discover_active_ble));
									}
								}

								@Override
								public void onFailed(int errorCode) {
									log("Avvio advertising BLE fallito: " + errorCode);
									stopDiscoveryIfCurrent(generation, app.getString(
											R.string.ajn_discover_scan_error, errorCode));
								}
							});
					if (!isCurrentSession(generation)) return;
					bleDiscoveryEngine.startDiscovery(
						new AJN_UserDiscoveryEngine.DiscoveryCallback() {
							@Override
							public void onDiscoveredPeer(DiscoveredPeer peer) {
								if (isCurrentSession(generation))
									addDiscoveredPeer(peer);
							}

							@Override
							public void onDiscoveryError(int errorCode) {
								if (isCurrentSession(generation)) {
									log("Scansione BLE fallita: " + errorCode);
									stopDiscoveryIfCurrent(generation,
											app.getString(R.string.ajn_discover_scan_error, errorCode));
								}
							}
						});
					if (isCurrentSession(generation)) log("Scansione BLE richiesta");
				}
			} catch (DbException e) {
				stopDiscoveryIfCurrent(generation,
						app.getString(R.string.ajn_discover_identity_error));
			} catch (IOException e) {
				log("Errore servizio GATT: " + e.getMessage());
				stopDiscoveryIfCurrent(generation,
						app.getString(R.string.ajn_discover_server_error));
			} catch (RuntimeException e) {
				log("Errore discovery: " + e.getMessage());
				stopDiscoveryIfCurrent(generation,
						app.getString(R.string.ajn_discover_runtime_error, e.getMessage()));
			}
		});
	}

	@android.annotation.SuppressLint("MissingPermission")
	public void startWifiDiscovery() {
		if (running) return;
		String permission = wifiPermissionForSdk(SDK_INT);
		if (SDK_INT >= 23 && app.checkPermission(permission, android.os.Process.myPid(),
				android.os.Process.myUid()) != PERMISSION_GRANTED) {
			status.setValue(app.getString(R.string.ajn_discover_permission_denied_wifi));
			return;
		}
		if (!isLocationEnabledForWiFiDirect(app)) {
			status.setValue(app.getString(R.string.ajn_discover_location_disabled));
			return;
		}

		WifiManager wifi = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
		WifiP2pManager manager =
				(WifiP2pManager) app.getSystemService(Context.WIFI_P2P_SERVICE);
		if (wifi == null || !wifi.isWifiEnabled() || manager == null) {
			status.setValue(app.getString(R.string.ajn_discover_wifi_off));
			return;
		}
		WifiP2pManager.Channel channel = manager.initialize(app, app.getMainLooper(), null);
		if (channel == null) {
			status.setValue(app.getString(R.string.ajn_discover_wifi_off));
			return;
		}
		final long generation;
		synchronized (sessionLock) {
			wifiMode = true;
			running = true;
			generation = ++sessionGeneration;
			wifiP2pManager = manager;
			wifiChannel = channel;
			mainHandler.postDelayed(stopSession, SESSION_DURATION_MS);
		}
		synchronized (membersLock) {
			discoveredMembers.clear();
		}
		members.setValue(Collections.emptyList());
		status.setValue(app.getString(R.string.ajn_discover_starting_wifi));
		BroadcastReceiver receiver = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				if (!isCurrentSession(generation)) return;
				if (WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION.equals(intent.getAction())
						&& intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
						== WifiP2pManager.WIFI_P2P_STATE_DISABLED) {
					stopDiscoveryIfCurrent(generation,
							app.getString(R.string.ajn_discover_wifi_off));
				} else if (WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION
						.equals(intent.getAction())) {
					manager.requestConnectionInfo(channel,
							info -> checkWifiGroup(info, generation, 0));
				}
			}
		};
		wifiReceiver = receiver;
		IntentFilter filter = new IntentFilter();
		filter.addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION);
		filter.addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION);
		registerReceiver(app, receiver, filter, true);
		try {
			manager.requestGroupInfo(channel, group -> {
				if (!isCurrentSession(generation)) return;
				if (group != null) {
					stopDiscoveryIfCurrent(generation, app.getString(
							R.string.ajn_discover_wifi_group_busy));
					return;
				}
				startWifiAdvertising(generation);
			});
		} catch (SecurityException e) {
			log("Permesso Wi-Fi Direct revocato: " + e.getMessage());
			stopDiscoveryIfCurrent(generation,
					app.getString(R.string.ajn_discover_permission_denied_wifi));
		}
	}

	static String wifiPermissionForSdk(int sdk) {
		return sdk >= 33 ? NEARBY_WIFI_DEVICES : ACCESS_FINE_LOCATION;
	}

	@android.annotation.SuppressLint("MissingPermission")
	private void checkWifiGroup(WifiP2pInfo info, long generation, int attempt) {
		Long expectedAttempt;
		synchronized (sessionLock) {
			expectedAttempt = wifiPendingMember == null ? null : wifiConnectAttempt;
		}
		checkWifiGroup(info, generation, attempt, expectedAttempt);
	}

	@android.annotation.SuppressLint("MissingPermission")
	private void checkWifiGroup(WifiP2pInfo info, long generation, int attempt,
			@Nullable Long expectedAttempt) {
		WifiP2pManager manager = wifiP2pManager;
		WifiP2pManager.Channel channel = wifiChannel;
		if (!isCurrentSession(generation) || manager == null || channel == null) return;
		if (!info.groupFormed) {
			onWifiConnectionInfo(info, null, null, generation);
			return;
		}
		synchronized (sessionLock) {
			if (expectedAttempt != null && (wifiPendingMember == null ||
					wifiConnectAttempt != expectedAttempt)) return;
			if (expectedAttempt == null && wifiPendingMember != null) return;
		}
		manager.requestGroupInfo(channel, group -> {
			if (!isCurrentSession(generation)) return;
			synchronized (sessionLock) {
				if (expectedAttempt != null && (wifiPendingMember == null ||
						wifiConnectAttempt != expectedAttempt)) return;
				if (expectedAttempt == null && wifiPendingMember != null) return;
			}
			String peerAddress = group == null ? null : findKnownWifiGroupPeerAddress(
					group, expectedAttempt);
			if (group != null && peerAddress != null) {
				onWifiConnectionInfo(info, group.getInterface(), peerAddress, generation);
			} else if (attempt < 20) {
				mainHandler.postDelayed(() -> {
					if (isCurrentSession(generation))
						manager.requestConnectionInfo(channel, current ->
								checkWifiGroup(current, generation, attempt + 1,
										expectedAttempt));
				}, 500);
			} else {
				log("Gruppo Wi-Fi Direct ignorato: nessun peer AJN riconosciuto");
			}
		});
	}

	@Nullable
	private String findKnownWifiGroupPeerAddress(WifiP2pGroup group,
			@Nullable Long expectedAttempt) {
		List<WifiP2pDevice> devices = new ArrayList<>(group.getClientList());
		WifiP2pDevice owner = group.getOwner();
		if (owner != null) devices.add(owner);
		List<String> deviceAddresses = new ArrayList<>();
		for (WifiP2pDevice device : devices) deviceAddresses.add(device.deviceAddress);
		String expectedAddress;
		synchronized (sessionLock) {
			if (expectedAttempt != null && (wifiPendingMember == null ||
					wifiConnectAttempt != expectedAttempt)) return null;
			if (expectedAttempt == null && wifiPendingMember != null) return null;
			expectedAddress = wifiPendingMember == null ? null : wifiPendingMember.getAddress();
		}
		Map<String, DiscoveredMember> knownMembers;
		synchronized (membersLock) {
			knownMembers = new LinkedHashMap<>(discoveredMembers);
		}
		return findKnownWifiGroupPeerAddress(deviceAddresses, expectedAddress, knownMembers);
	}

	@Nullable
	static String findKnownWifiGroupPeerAddress(List<String> deviceAddresses,
			@Nullable String expectedAddress, Map<String, DiscoveredMember> knownMembers) {
		for (String address : deviceAddresses) {
			if (expectedAddress != null) {
				if (expectedAddress.equals(address)) return address;
			} else {
				DiscoveredMember member = knownMembers.get(address);
				if (member != null && member.getPeer().getTransportType() ==
						DiscoveredPeer.TransportType.WIFI_DIRECT) return address;
			}
		}
		return null;
	}

	@SuppressLint("StringFormatInvalid")
	private void startWifiAdvertising(long generation) {
		ioExecutor.execute(() -> {
			try {
				LocalAuthor author = identityManager.getLocalAuthor();
				byte[] key = crypto.hash(TOKEN_KEY_LABEL, author.getPrivateKey().getEncoded());
				byte[] token = tokenGenerator.generateCurrentToken(new SecretKey(key));
				synchronized (sessionLock) {
					if (!isCurrentSession(generation)) return;
					wifiDiscoveryEngine.startAdvertising(token,
							new AJN_UserDiscoveryEngine.AdvertisingResult() {
								@Override
								public void onStarted() {
									if (isCurrentSession(generation))
										postStatus(app.getString(
												R.string.ajn_discover_active_wifi));
								}

								@SuppressLint("StringFormatInvalid")
								@Override
								public void onFailed(int errorCode) {
									stopDiscoveryIfCurrent(generation, app.getString(
											R.string.ajn_discover_wifi_error, "" + errorCode));
								}
							});
					if (!isCurrentSession(generation)) return;
					startWifiScanning(generation);
				}
			} catch (DbException e) {
				stopDiscoveryIfCurrent(generation,
						app.getString(R.string.ajn_discover_identity_error));
			} catch (RuntimeException e) {
				log("Errore discovery Wi-Fi Direct: " + e.getMessage());
				stopDiscoveryIfCurrent(generation, app.getString(
						R.string.ajn_discover_wifi_error, e.getMessage()));
			}
		});
	}

	private void startWifiScanning(long generation) {
		wifiDiscoveryEngine.startDiscovery(new AJN_UserDiscoveryEngine.DiscoveryCallback() {
			@Override
			public void onDiscoveredPeer(DiscoveredPeer peer) {
				if (isCurrentSession(generation)) addDiscoveredPeer(peer);
			}

			@SuppressLint("StringFormatInvalid")
			@Override
			public void onDiscoveryError(int errorCode) {
				stopDiscoveryIfCurrent(generation, app.getString(
						R.string.ajn_discover_wifi_error, "" + errorCode));
			}
		});
	}

	private void onWifiConnectionInfo(WifiP2pInfo info, @Nullable String groupInterface,
			@Nullable String peerAddress, long generation) {
		AJN_TransportSession disconnectedSession = null;
		AJN_WifiDirectTransport.Server disconnectedServer = null;
		PendingDecision disconnectedDecision = null;
		boolean restartScanning = false;
		boolean pendingDisconnected = false;
		long groupGeneration;
		synchronized (sessionLock) {
			if (!isCurrentSession(generation)) return;
			if (!info.groupFormed) {
				restartScanning = wifiGroupHandled;
				wifiGroupHandled = false;
				wifiGroupFormedBySession = false;
				wifiIsGroupOwner = false;
				wifiTransportConnected = false;
				disconnectedSession = activeSession;
				if (disconnectedSession != null) {
					disconnectedDecision = pendingDecision;
					pendingDecision = null;
				}
				disconnectedServer = wifiServer;
				wifiServer = null;
				pendingDisconnected = restartScanning && wifiPendingMember != null;
				groupGeneration = ++wifiGroupGeneration;
			} else {
				if (wifiGroupHandled ||
						peerAddress == null ||
						(!info.isGroupOwner && info.groupOwnerAddress == null)) return;
				wifiGroupHandled = true;
				wifiGroupFormedBySession = true;
				wifiIsGroupOwner = info.isGroupOwner;
				groupGeneration = ++wifiGroupGeneration;
			}
		}
		if (!info.groupFormed) {
			if (disconnectedSession != null) closeSession(disconnectedSession);
			if (disconnectedServer != null) disconnectedServer.stop();
			if (disconnectedDecision != null) {
				disconnectedDecision.latch.countDown();
				incomingRequest.postValue(null);
			}
			if (pendingDisconnected)
				wifiConnectionFailed(generation, new IOException("Wi-Fi P2P disconnected"));
			if (restartScanning && isCurrentSession(generation)) startWifiScanning(generation);
			return;
		}
		if (info.isGroupOwner) {
			ioExecutor.execute(() -> {
				try {
					InetAddress bindAddress = getWifiGroupAddress(groupInterface);
					AJN_WifiDirectTransport.Server server =
							new AJN_WifiDirectTransport.Server(
									AJN_WifiDirectTransport.DEFAULT_PORT,
									bindAddress,
									session -> onWifiSocketConnected(session, generation,
											groupGeneration, peerAddress));
					synchronized (sessionLock) {
						if (!isCurrentWifiGroup(generation, groupGeneration)) return;
						wifiServer = server;
						server.start();
					}
				} catch (IOException e) {
					wifiConnectionFailed(generation, e);
				}
			});
		} else {
			ioExecutor.execute(() -> {
				IOException failure = null;
				for (int i = 0; i < 20 &&
						isCurrentWifiGroup(generation, groupGeneration); i++) {
					try {
						AJN_TransportSession session = AJN_WifiDirectTransport.Client
								.connectSocket(info.groupOwnerAddress.getHostAddress(),
										AJN_WifiDirectTransport.DEFAULT_PORT,
										info.groupOwnerAddress.getHostAddress(), 1000);
						onWifiSocketConnected(session, generation, groupGeneration,
								peerAddress);
						return;
					} catch (IOException e) {
						failure = e;
						try {
							Thread.sleep(500);
						} catch (InterruptedException interrupted) {
							Thread.currentThread().interrupt();
							return;
						}
					}
				}
				if (failure != null && isCurrentWifiGroup(generation, groupGeneration))
					wifiConnectionFailed(generation, failure);
			});
		}
	}

	static InetAddress getWifiGroupAddress(@Nullable String interfaceName) throws IOException {
		if (interfaceName == null || interfaceName.isEmpty())
			throw new IOException("Wi-Fi P2P interface unavailable");
		NetworkInterface network = NetworkInterface.getByName(interfaceName);
		if (network == null) throw new IOException("Wi-Fi P2P interface not found");
		Enumeration<InetAddress> addresses = network.getInetAddresses();
		while (addresses.hasMoreElements()) {
			InetAddress address = addresses.nextElement();
			if (address instanceof Inet4Address && !address.isAnyLocalAddress() &&
					!address.isLoopbackAddress()) return address;
		}
		throw new IOException("Wi-Fi P2P IPv4 address unavailable");
	}

	private boolean isCurrentWifiGroup(long generation, long groupGeneration) {
		synchronized (sessionLock) {
			return isCurrentSession(generation) && wifiGroupHandled &&
					wifiGroupGeneration == groupGeneration;
		}
	}

	private void onWifiSocketConnected(AJN_TransportSession session, long generation,
			long groupGeneration, @Nullable String peerAddress) {
		DiscoveredMember outgoing;
		synchronized (sessionLock) {
			if (!isCurrentWifiGroup(generation, groupGeneration) || activeSession != null ||
					(wifiPendingMember == null &&
							!connectionBusy.compareAndSet(false, true))) {
				closeSession(session);
				return;
			}
			outgoing = wifiPendingMember;
			wifiPendingMember = null;
			activeSession = session;
			wifiTransportConnected = true;
			isLoading.postValue(true);
		}
		ioExecutor.execute(() -> {
			if (outgoing == null) handleIncomingConnection(session, generation,
					peerAddress == null ? session.getPeerAddress() : peerAddress);
			else handleOutgoingConnection(outgoing, session, generation);
		});
	}

	@android.annotation.SuppressLint("MissingPermission")
	private void connectWifi(DiscoveredMember member, long generation) {
		WifiP2pManager manager;
		WifiP2pManager.Channel channel;
		long attempt;
		synchronized (sessionLock) {
			if (!isCurrentSession(generation)) return;
			manager = wifiP2pManager;
			channel = wifiChannel;
			if (manager == null || channel == null || member.getWifiP2pDevice() == null) {
				postStatus(app.getString(R.string.ajn_discover_wifi_off));
				return;
			}
			if (wifiGroupHandled || !connectionBusy.compareAndSet(false, true)) {
				postStatus(app.getString(R.string.ajn_discover_busy));
				return;
			}
			wifiPendingMember = member;
			attempt = ++wifiConnectAttempt;
			isLoading.postValue(true);
		}
		WifiP2pConfig config = new WifiP2pConfig();
		config.deviceAddress = member.getAddress();
		config.groupOwnerIntent = 0;
		try {
			manager.connect(channel, config, new WifiP2pManager.ActionListener() {
				@Override
				public void onSuccess() {
					log("Negoziazione Wi-Fi Direct avviata");
				}

				@Override
				public void onFailure(int reason) {
					wifiConnectionFailed(generation, attempt,
							new IOException("Wi-Fi P2P connect: " + reason));
				}
			});
		} catch (SecurityException e) {
			wifiConnectionFailed(generation, attempt,
					new IOException("Wi-Fi permission denied", e));
			return;
		}
		mainHandler.postDelayed(() -> {
			wifiConnectionFailed(generation, attempt,
					new IOException("Wi-Fi P2P connection timed out"));
		}, TimeUnit.SECONDS.toMillis(90));
	}

	private void wifiConnectionFailed(long generation, IOException error) {
		wifiConnectionFailed(generation, null, error);
	}

	@SuppressLint("StringFormatInvalid")
	private void wifiConnectionFailed(long generation, @Nullable Long attempt,
			IOException error) {
		synchronized (sessionLock) {
			if (!isCurrentSession(generation)) return;
			if (attempt != null &&
					(wifiPendingMember == null || wifiConnectAttempt != attempt)) return;
			endWifiConnection(generation);
			wifiPendingMember = null;
			connectionBusy.set(false);
			isLoading.postValue(false);
		}
		log("Connessione Wi-Fi Direct fallita: " + error.getMessage());
		postStatus(app.getString(R.string.ajn_discover_wifi_error, error.getMessage()));
	}

	@android.annotation.SuppressLint("MissingPermission")
	private void endWifiConnection(long generation) {
		AJN_WifiDirectTransport.Server server;
		WifiP2pManager manager;
		WifiP2pManager.Channel channel;
		boolean groupFormed;
		boolean isGroupOwner;
		boolean transportConnected;
		boolean cancelConnect;
		synchronized (sessionLock) {
			if (!isCurrentSession(generation) || !wifiMode) return;
			server = wifiServer;
			wifiServer = null;
			manager = wifiP2pManager;
			channel = wifiChannel;
			groupFormed = wifiGroupFormedBySession;
			isGroupOwner = wifiIsGroupOwner;
			transportConnected = wifiTransportConnected;
			wifiGroupFormedBySession = false;
			wifiIsGroupOwner = false;
			wifiTransportConnected = false;
			wifiGroupGeneration++;
			cancelConnect = wifiPendingMember != null && !groupFormed;
		}
		if (server != null) server.stop();
		logWifiGroupCleanup(groupFormed, isGroupOwner, transportConnected);
		if (manager != null && channel != null) {
			try {
				cleanupWifiP2pConnection(manager, channel, groupFormed,
						cancelConnect, wifiCleanupListener(groupFormed
								? (isGroupOwner ? "remove owned group" : "leave peer group")
								: "cancel"));
			} catch (SecurityException e) {
				log("Pulizia Wi-Fi Direct fallita: " + e.getMessage());
			}
		}
	}

	static boolean cleanupWifiP2pConnection(WifiP2pManager manager,
			WifiP2pManager.Channel channel, boolean groupFormed,
			boolean connectionPending, WifiP2pManager.ActionListener listener) {
		if (groupFormed) {
			manager.removeGroup(channel, listener);
			return true;
		} else if (connectionPending) {
			manager.cancelConnect(channel, listener);
			return true;
		}
		return false;
	}

	private void logWifiGroupCleanup(boolean groupFormed, boolean isGroupOwner,
			boolean transportConnected) {
		if (!groupFormed) return;
		log("Chiusura gruppo Wi-Fi Direct; ruolo locale: "
				+ (isGroupOwner ? "Group Owner" : "client")
				+ ", socket TCP: " + (transportConnected ? "attiva" : "non avviata"));
	}

	private WifiP2pManager.ActionListener wifiCleanupListener(String operation) {
		return wifiCleanupListener(operation, null);
	}

	private WifiP2pManager.ActionListener wifiCleanupListener(String operation,
			@Nullable WifiP2pManager.Channel channelToClose) {
		return new WifiP2pManager.ActionListener() {
			@Override
			public void onSuccess() {
				if (channelToClose != null) closeWifiP2pChannel(channelToClose);
			}

			@Override
			public void onFailure(int reason) {
				log("Wi-Fi Direct " + operation + " fallito: " + reason);
				if (channelToClose != null) closeWifiP2pChannel(channelToClose);
			}
		};
	}

	/**
	 * Channel.close() was added in API 27; older supported versions expose no public close API.
	 */
	boolean closeWifiP2pChannel(WifiP2pManager.Channel channel) {
		if (SDK_INT < O_MR1) return false;
		try {
			channel.close();
			return true;
		} catch (RuntimeException e) {
			log("Chiusura canale Wi-Fi Direct fallita: " + e.getMessage());
			return false;
		}
	}

	public void stopDiscovery() {
		stopDiscovery(app.getString(R.string.ajn_discover_stopped));
	}

	private void stopDiscovery(String finalStatus) {
		stopDiscovery(finalStatus, null);
	}

	private void stopDiscovery(String finalStatus, @Nullable Long expectedGeneration) {
		AJN_GattTransport.Server server;
		AJN_WifiDirectTransport.Server directServer;
		BroadcastReceiver receiver;
		WifiP2pManager manager;
		WifiP2pManager.Channel channel;
		boolean groupFormed;
		boolean isGroupOwner;
		boolean transportConnected;
		boolean cancelConnect;
		boolean stopWifi;
		AJN_TransportSession session;
		PendingDecision decision;
		synchronized (sessionLock) {
			if (expectedGeneration != null && (!running ||
					sessionGeneration != expectedGeneration)) return;
			running = false;
			sessionGeneration++;
			mainHandler.removeCallbacks(stopSession);
			server = gattServer;
			gattServer = null;
			directServer = wifiServer;
			wifiServer = null;
			receiver = wifiReceiver;
			wifiReceiver = null;
			manager = wifiP2pManager;
			wifiP2pManager = null;
			channel = wifiChannel;
			wifiChannel = null;
			groupFormed = wifiGroupFormedBySession;
			isGroupOwner = wifiIsGroupOwner;
			transportConnected = wifiTransportConnected;
			wifiGroupFormedBySession = false;
			wifiIsGroupOwner = false;
			wifiTransportConnected = false;
			wifiGroupHandled = false;
			cancelConnect = wifiPendingMember != null && !groupFormed;
			wifiPendingMember = null;
			stopWifi = wifiMode;
			session = activeSession;
			activeSession = null;
			decision = pendingDecision;
			pendingDecision = null;
			connectionBusy.set(false);
			if (stopWifi) {
				try {
					wifiDiscoveryEngine.stopDiscovery();
				} catch (SecurityException e) {
					log("Arresto discovery Wi-Fi Direct fallito: " + e.getMessage());
				}
			} else bleDiscoveryEngine.stopDiscovery();
		}
		closeSession(session);
		if (server != null) server.close();
		if (directServer != null) directServer.stop();
		logWifiGroupCleanup(groupFormed, isGroupOwner, transportConnected);
		if (receiver != null) app.unregisterReceiver(receiver);
		if (channel != null) {
			boolean cleanupStarted = false;
			if (manager != null) {
				try {
					cleanupStarted = cleanupWifiP2pConnection(manager, channel,
							groupFormed, cancelConnect, wifiCleanupListener(groupFormed
									? (isGroupOwner ? "remove owned group" :
									"leave peer group") : "cancel", channel));
				} catch (SecurityException e) {
					log("Pulizia Wi-Fi Direct fallita: " + e.getMessage());
				}
			}
			if (!cleanupStarted) closeWifiP2pChannel(channel);
		}
		if (decision != null) decision.latch.countDown();
		incomingRequest.postValue(null);
		isLoading.postValue(false);
		postStatus(finalStatus);
	}

	// The selected transport decides which runtime permission is required.
	@SuppressLint("MissingPermission")
	public void sendContactRequest(DiscoveredMember member) {
		if (!running) {
			status.setValue(app.getString(R.string.ajn_discover_start_before_request));
			return;
		}
		long generation;
		synchronized (sessionLock) {
			generation = sessionGeneration;
		}
		if (member.getTransportType() == DiscoveredPeer.TransportType.WIFI_DIRECT)
			connectWifi(member, generation);
		else ioExecutor.execute(() -> connectAndRequest(member, generation));
	}

	public void respondToIncomingRequest(@Nullable String requestId, boolean accepted) {
		synchronized (sessionLock) {
			PendingDecision decision = pendingDecision;
			if (decision == null || !decision.id.equals(requestId) || decision.decided) return;
			decision.decided = true;
			decision.accepted = accepted;
			decision.latch.countDown();
		}
	}

	private void addDiscoveredPeer(DiscoveredPeer peer) {
		if (!running) return;
		String address = peer.getAddress();
		synchronized (membersLock) {
			DiscoveredMember old = discoveredMembers.get(address);
			DiscoveredMember member = old == null
					? new DiscoveredMember(peer, null)
					: new DiscoveredMember(peer, old.getRole());
			discoveredMembers.put(address, member);
			members.postValue(new ArrayList<>(discoveredMembers.values()));
		}
	}

	private void updateMemberRole(String address, AJN_Role role) {
		synchronized (membersLock) {
			DiscoveredMember current = discoveredMembers.get(address);
			if (current != null) {
				discoveredMembers.put(address,
						new DiscoveredMember(current.getPeer(), role));
				members.postValue(new ArrayList<>(discoveredMembers.values()));
			}
		}
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	private void startIncomingListener(long generation) throws IOException {
		AJN_GattTransport.Server server = new AJN_GattTransport.Server(app, session -> {
			synchronized (sessionLock) {
				if (!isCurrentSession(generation) ||
						!connectionBusy.compareAndSet(false, true)) {
					session.close();
					return;
				}
				activeSession = session;
				isLoading.postValue(true);
			}
			ioExecutor.execute(() -> handleIncomingConnection(
					session, generation, session.getPeerAddress()));
		});
		synchronized (sessionLock) {
			if (!isCurrentSession(generation)) {
				server.close();
				return;
			}
			gattServer = server;
		}
		server.start();
		log("Servizio GATT AJN registrato");
	}

	private void handleIncomingConnection(AJN_TransportSession session, long generation,
			String peerAddress) {
		log("Connessione AJN in ingresso");
		AJN_DiscoveryProtocolHandler protocol = null;
		PendingDecision decision = null;
		boolean completed = false;
		try {
			protocol = new AJN_DiscoveryProtocolHandler(crypto, roleProofManager);
			LocalAuthor localAuthor = identityManager.getLocalAuthor();
			AJN_Role localRole = scoreManager.getAjnAuthor(localAuthor).getRole();
			RequestListener listener = new RequestListener(peerAddress, generation);
			log("[FASE 3] Esecuzione Handshake ricevente...");
			if (!protocol.performHandshake(session.getInputStream(),
					session.getOutputStream(), false)) {
				log("[FASE 3] Handshake ricevente fallito");
				return;
			}
			log("[FASE 3] Handshake completato. [FASE 4] Scambio e verifica prova AJN...");
			if (!protocol.exchangeAndVerifyRoleProof(session.getInputStream(),
					session.getOutputStream(), localRole, localAuthorKeyPair(localAuthor),
					listener)) {
				log("[FASE 4] Verifica prova di ruolo AJN fallita");
				return;
			}
			log("[FASE 4] Firma valida; ruolo autodichiarato. In attesa di richiesta...");

			decision = listener.decision;
			synchronized (sessionLock) {
				if (!isCurrentSession(generation)) return;
				pendingDecision = decision;
			}
			protocol.receiveContactRequest(session.getInputStream(), listener);
			postStatus(app.getString(R.string.ajn_discover_request_pending));
			log("[FASE 5] Richiesta di contatto ricevuta; mostrata finestra di dialogo all'utente");
			if (!decision.latch.await(INCOMING_REQUEST_TIMEOUT_MS,
					TimeUnit.MILLISECONDS)) {
				postStatus(app.getString(R.string.ajn_discover_request_timeout));
				log("[FASE 5] Timeout in attesa della decisione dell'utente");
				return;
			}
			if (!isCurrentSession(generation)) return;
			log("[FASE 5] Risposta utente: " + (decision.accepted ? "ACCETTATA" : "RIFIUTATA"));
			protocol.sendContactResponse(session.getOutputStream(), decision.accepted);
			synchronized (sessionLock) {
				if (pendingDecision == decision) {
					incomingRequest.postValue(null);
					pendingDecision = null;
				}
			}
			if (decision.accepted) {
				log("[FASE 6] Avvio Contact Exchange Briar...");
				completed = performContactExchange(protocol, session, generation);
			} else {
				postStatus(app.getString(R.string.ajn_discover_rejected));
				completed = true;
			}
		} catch (DbException e) {
			log("Errore DB identita' locale: " + e.getMessage());
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_identity_error));
		} catch (IOException e) {
			log("Errore IO connessione in ingresso: " + e.getMessage());
			if (isCurrentSession(generation)) postStatus(app.getString(
					R.string.ajn_discover_connection_interrupted));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			log("Thread interrotto durante l'attesa");
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_connection_interrupted));
		} finally {
			synchronized (sessionLock) {
				if (pendingDecision == decision) {
					pendingDecision = null;
					incomingRequest.postValue(null);
				}
			}
			try {
				if (protocol != null) protocol.closeTextReader();
				if (completed) session.finish();
			} catch (IOException e) {
				log("Chiusura connessione incompleta: " + e.getMessage());
			} finally {
				closeSession(session);
				releaseConnection(session, generation);
			}
		}
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	private void connectAndRequest(DiscoveredMember member, long generation) {
		AJN_GattTransport.Client session = new AJN_GattTransport.Client(app, member.getDevice());
		synchronized (sessionLock) {
			if (!isCurrentSession(generation)) {
				session.close();
				return;
			}
			if (!connectionBusy.compareAndSet(false, true)) {
				session.close();
				postStatus(app.getString(R.string.ajn_discover_busy));
				log("Impossibile avviare connessione: sistema occupato");
				return;
			}
			activeSession = session;
			isLoading.postValue(true);
		}
		try {
			if (!hasConnectPermission())
				throw new IOException(app.getString(
						R.string.ajn_discover_connect_permission));
			session.connect();
			handleOutgoingConnection(member, session, generation);
		} catch (IOException e) {
			log("ERRORE RICHIESTA CONTATTO: " + e.getMessage());
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_request_failed,
						e.getMessage()));
			closeSession(session);
			releaseConnection(session, generation);
		}
	}

	private void handleOutgoingConnection(DiscoveredMember member,
			AJN_TransportSession session, long generation) {
		log("=== AVVIO RICHIESTA CONTATTO ===");
		AJN_DiscoveryProtocolHandler protocol = null;
		boolean completed = false;
		try {
			protocol = new AJN_DiscoveryProtocolHandler(crypto, roleProofManager);
			log("Connessione pronta");
			LocalAuthor localAuthor = identityManager.getLocalAuthor();
			AJN_Role localRole = scoreManager.getAjnAuthor(localAuthor).getRole();
			log("[FASE 3] Esecuzione Handshake iniziatore...");
			if (!protocol.performHandshake(session.getInputStream(),
					session.getOutputStream(), true)) {
				throw new IOException(app.getString(
						R.string.ajn_discover_handshake_failed));
			}
			log("[FASE 3] Handshake completato. [FASE 4] Scambio prova di ruolo...");
			if (!protocol.exchangeAndVerifyRoleProof(session.getInputStream(),
					session.getOutputStream(), localRole, localAuthorKeyPair(localAuthor),
					new ProtocolCallbacks(member.getAddress(), generation))) {
				throw new IOException(app.getString(R.string.ajn_discover_proof_failed));
			}
			log("[FASE 4] Firma valida; ruolo autodichiarato. [FASE 5] Invio richiesta...");
			protocol.sendContactRequest(session.getOutputStream(), localAuthor.getName(),
					app.getString(R.string.ajn_discover_request_message));
			postStatus(app.getString(R.string.ajn_discover_waiting_response));
			log("[FASE 5] In attesa della risposta dal destinatario...");
			if (protocol.receiveContactResponse(session.getInputStream(),
					new ProtocolCallbacks(member.getAddress(), generation))) {
				log("[FASE 5] Richiesta ACCETTATA dal destinatario! [FASE 6] Avvio scambio contatti Briar...");
				completed = performContactExchange(protocol, session, generation);
			} else {
				log("[FASE 5] Richiesta RIFIUTATA dal destinatario");
				postStatus(app.getString(R.string.ajn_discover_rejected));
				completed = true;
			}
		} catch (DbException e) {
			log("Errore DB identita' locale: " + e.getMessage());
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_identity_error));
		} catch (IOException e) {
			log("ERRORE RICHIESTA CONTATTO: " + e.getMessage());
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_request_failed,
						e.getMessage()));
		} finally {
			try {
				if (protocol != null) protocol.closeTextReader();
				if (completed) session.finish();
			} catch (IOException e) {
				log("Chiusura connessione incompleta: " + e.getMessage());
			} finally {
				closeSession(session);
				releaseConnection(session, generation);
			}
		}
	}

	private boolean performContactExchange(AJN_DiscoveryProtocolHandler protocol,
			AJN_TransportSession session, long generation) {
		try {
			Contact contact = keyAgreementBridge.performContactExchange(
					session.getInputStream(), session.getOutputStream(),
					protocol.getAgreementSession());
			log("[FASE 6] Scambio contatti completato");
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_contact_added,
						contact.getAuthor().getName()));
			return true;
		} catch (IOException | DbException e) {
			log("[FASE 6] Scambio contatti fallito: " + e.getMessage());
			if (isCurrentSession(generation))
				postStatus(app.getString(R.string.ajn_discover_exchange_failed,
						e.getMessage()));
			return false;
		}
	}

	private KeyPair localAuthorKeyPair(LocalAuthor author) {
		return new KeyPair(author.getPublicKey(), author.getPrivateKey());
	}

	private boolean hasConnectPermission() {
		return SDK_INT < 31 || app.checkPermission(BLUETOOTH_CONNECT,
				android.os.Process.myPid(), android.os.Process.myUid())
				== PERMISSION_GRANTED;
	}

	private void postStatus(String message) {
		status.postValue(message);
	}

	private boolean isCurrentSession(long generation) {
		synchronized (sessionLock) {
			return running && generation == sessionGeneration;
		}
	}

	private void stopDiscoveryIfCurrent(long generation, String message) {
		stopDiscovery(message, generation);
	}

	private void releaseConnection(AJN_TransportSession session, long generation) {
		synchronized (sessionLock) {
			if (isCurrentSession(generation) && activeSession == session) {
				activeSession = null;
				endWifiConnection(generation);
				connectionBusy.set(false);
				isLoading.postValue(false);
			}
		}
	}

	private void closeSession(@Nullable AJN_TransportSession session) {
		if (session == null) return;
		try {
			session.close();
		} catch (IOException e) {
			log("Errore chiusura connessione: " + e.getMessage());
		}
	}

	@Override
	protected void onCleared() {
		stopDiscovery(app.getString(R.string.ajn_discover_stopped));
	}

	public static final class DiscoveredMember {
		private final DiscoveredPeer peer;
		@Nullable
		private final AJN_Role role;

		public DiscoveredMember(DiscoveredPeer peer, @Nullable AJN_Role role) {
			this.peer = peer;
			this.role = role;
		}

		public DiscoveredMember(BluetoothDevice device, byte[] ephemeralToken,
				@Nullable AJN_Role role) {
			this(new DiscoveredPeer(device, ephemeralToken), role);
		}

		public DiscoveredMember(WifiP2pDevice device, byte[] ephemeralToken,
				@Nullable AJN_Role role) {
			this(new DiscoveredPeer(device, ephemeralToken), role);
		}

		public DiscoveredPeer getPeer() {
			return peer;
		}

		@Nullable
		public BluetoothDevice getDevice() {
			return peer.getBluetoothDevice();
		}

		@Nullable
		public WifiP2pDevice getWifiP2pDevice() {
			return peer.getWifiP2pDevice();
		}

		public DiscoveredPeer.TransportType getTransportType() {
			return peer.getTransportType();
		}

		public String getAddress() {
			return peer.getAddress();
		}

		public String getName() {
			return peer.getName();
		}

		public byte[] getEphemeralToken() {
			return peer.getEphemeralToken();
		}

		@Nullable
		public AJN_Role getRole() {
			return role;
		}
	}

	public static final class IncomingRequest {
		private final String id;
		@Nullable
		private final AJN_Role role;
		private final String alias;
		private final String message;
		private final boolean communityVerified;

		private IncomingRequest(String id, @Nullable AJN_Role role, String alias,
				String message, boolean communityVerified) {
			this.id = id;
			this.role = role;
			this.alias = alias;
			this.message = message;
			this.communityVerified = communityVerified;
		}

		public String getId() {
			return id;
		}

		public String getAlias() {
			return alias;
		}

		public String getMessage() {
			return message;
		}

		public boolean isCommunityVerified() {
			return communityVerified;
		}

		@Nullable
		public AJN_Role getRole() {
			return role;
		}
	}

	private final class RequestListener
			implements AJN_DiscoveryProtocolHandler.ProtocolListener {
		private final String address;
		private final long generation;
		private final PendingDecision decision = new PendingDecision();
		@Nullable
		private AJN_Role role;

		private RequestListener(String address, long generation) {
			this.address = address;
			this.generation = generation;
		}

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus verificationStatus) {
			this.role = role;
			if (isCurrentSession(generation)) updateMemberRole(address, role);
		}

		@Override
		public void onContactRequestReceived(String alias, String message) {
			synchronized (sessionLock) {
				if (pendingDecision == decision)
					incomingRequest.postValue(
							new IncomingRequest(decision.id, role, alias, message, false));
			}
		}

		@Override
		public void onContactResponseReceived(boolean accepted) { }

		@Override
		public void onError(String message) {
			if (isCurrentSession(generation)) postStatus(message);
		}
	}

	private final class ProtocolCallbacks
			implements AJN_DiscoveryProtocolHandler.ProtocolListener {
		private final String address;
		private final long generation;

		private ProtocolCallbacks(String address, long generation) {
			this.address = address;
			this.generation = generation;
		}

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus verificationStatus) {
			if (isCurrentSession(generation)) {
				updateMemberRole(address, role);
				postStatus(app.getString(R.string.ajn_discover_role_status,
						role.name()));
			}
		}

		@Override
		public void onContactRequestReceived(String alias, String message) { }

		@Override
		public void onContactResponseReceived(boolean accepted) { }

		@Override
		public void onError(String message) {
			if (isCurrentSession(generation)) postStatus(message);
		}
	}

	private static final class PendingDecision {
		private final String id = UUID.randomUUID().toString();
		private final CountDownLatch latch = new CountDownLatch(1);
		private volatile boolean accepted;
		private boolean decided;

	}

}
