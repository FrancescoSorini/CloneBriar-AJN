package org.briarproject.briar.android.contact.ajndiscover;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.Looper;

import org.briarproject.bramble.api.contact.Contact;
import org.briarproject.bramble.api.crypto.CryptoComponent;
import org.briarproject.bramble.api.crypto.KeyPair;
import org.briarproject.bramble.api.crypto.SecretKey;
import org.briarproject.bramble.api.db.DbException;
import org.briarproject.bramble.api.identity.AJN_Role;
import org.briarproject.bramble.api.identity.IdentityManager;
import org.briarproject.bramble.api.identity.LocalAuthor;
import org.briarproject.bramble.api.lifecycle.IoExecutor;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_DiscoveryProtocolHandler;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_EphemeralTokenGenerator;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_KeyAgreementBridge;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus;
import org.briarproject.briar.R;
import org.briarproject.briar.api.identity.AJN_ScoreManager;
import org.briarproject.nullsafety.NotNullByDefault;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.annotation.Nullable;
import javax.inject.Inject;

import androidx.annotation.RequiresPermission;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import static android.Manifest.permission.BLUETOOTH_CONNECT;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.os.Build.VERSION.SDK_INT;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine.AJN_SERVICE_UUID;

@NotNullByDefault
public class AJN_DiscoverMembersViewModel extends ViewModel {

	private static final long SESSION_DURATION_MS = TimeUnit.MINUTES.toMillis(5);
	private static final long INCOMING_REQUEST_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(2);
	private static final String TOKEN_KEY_LABEL =
			"org.briarproject.ajn.BLE_TOKEN_KEY";

	private final Application app;
	private final Executor ioExecutor;
	private final AJN_BrambleBLEDiscoveryEngine discoveryEngine;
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
	private final Object membersLock = new Object();
	private final Map<String, DiscoveredMember> discoveredMembers =
			new LinkedHashMap<>();
	private final AtomicBoolean connectionBusy = new AtomicBoolean();

	@Nullable
	private BluetoothServerSocket serverSocket;
	@Nullable
	private BluetoothSocket activeSocket;
	@Nullable
	private PendingDecision pendingDecision;
	private volatile boolean running;

	private final Runnable stopSession;

	@Inject
	AJN_DiscoverMembersViewModel(
			Application app,
			@IoExecutor Executor ioExecutor,
			AJN_BrambleBLEDiscoveryEngine discoveryEngine,
			AJN_EphemeralTokenGenerator tokenGenerator,
			AJN_RoleProofManager roleProofManager,
			AJN_KeyAgreementBridge keyAgreementBridge,
			CryptoComponent crypto,
			IdentityManager identityManager,
			AJN_ScoreManager scoreManager) {
		this.app = app;
		this.ioExecutor = ioExecutor;
		this.discoveryEngine = discoveryEngine;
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

	public boolean isDiscoveryRunning() {
		return running;
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	public void startDiscovery() {
		if (running) return;
		if (!hasConnectPermission()) {
			status.setValue(app.getString(R.string.ajn_discover_permission_denied));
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
		running = true;
		synchronized (membersLock) {
			discoveredMembers.clear();
		}
		members.setValue(Collections.emptyList());
		status.setValue(app.getString(R.string.ajn_discover_active));
		mainHandler.removeCallbacks(stopSession);
		mainHandler.postDelayed(stopSession, SESSION_DURATION_MS);

		ioExecutor.execute(() -> {
			try {
				LocalAuthor localAuthor = identityManager.getLocalAuthor();
				byte[] keyBytes = crypto.hash(TOKEN_KEY_LABEL,
						localAuthor.getPrivateKey().getEncoded());
				SecretKey tokenKey = new SecretKey(keyBytes);
				if (!running) return;
				discoveryEngine.startAdvertising(
						tokenGenerator.generateCurrentToken(tokenKey));
				discoveryEngine.startScanning(
						new AJN_BrambleBLEDiscoveryEngine.DiscoveryCallback() {
							@Override
							public void onDiscoveredDevice(BluetoothDevice device,
									byte[] ephemeralToken) {
								addDiscoveredDevice(device, ephemeralToken);
							}

							@Override
							public void onDiscoveryError(int errorCode) {
								postStatus(app.getString(R.string.ajn_discover_scan_error,
										errorCode));
							}
						});
				startIncomingListener(adapter);
			} catch (DbException e) {
				stopDiscovery(app.getString(R.string.ajn_discover_identity_error));
			} catch (IOException e) {
				stopDiscovery(app.getString(R.string.ajn_discover_server_error));
			} catch (RuntimeException e) {
				stopDiscovery(app.getString(R.string.ajn_discover_server_error));
				postStatus(app.getString(R.string.ajn_discover_runtime_error,
						e.getMessage()));
			}
		});
	}

	public void stopDiscovery() {
		stopDiscovery(app.getString(R.string.ajn_discover_stopped));
	}

	private void stopDiscovery(String finalStatus) {
		running = false;
		mainHandler.removeCallbacks(stopSession);
		discoveryEngine.stop();
		BluetoothServerSocket server = serverSocket;
		serverSocket = null;
		if (server != null) {
			try {
				server.close();
			} catch (IOException e) {
				postStatus(app.getString(R.string.ajn_discover_stop_error));
			}
		}
		BluetoothSocket socket = activeSocket;
		activeSocket = null;
		if (socket != null) {
			try {
				socket.close();
			} catch (IOException e) {
				postStatus(app.getString(R.string.ajn_discover_socket_close_error));
			}
		}
		PendingDecision decision = pendingDecision;
		pendingDecision = null;
		if (decision != null) decision.latch.countDown();
		incomingRequest.postValue(null);
		postStatus(finalStatus);
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	public void sendContactRequest(DiscoveredMember member) {
		if (!running) {
			status.setValue(app.getString(R.string.ajn_discover_start_before_request));
			return;
		}
		ioExecutor.execute(() -> connectAndRequest(member));
	}

	public void respondToIncomingRequest(boolean accepted) {
		PendingDecision decision = pendingDecision;
		if (decision == null) return;
		decision.accepted = accepted;
		decision.latch.countDown();
	}

	private void addDiscoveredDevice(BluetoothDevice device, byte[] token) {
		if (!running) return;
		String address = device.getAddress();
		synchronized (membersLock) {
			DiscoveredMember old = discoveredMembers.get(address);
			DiscoveredMember member = old == null
					? new DiscoveredMember(device, token, null)
					: new DiscoveredMember(device, token, old.getRole());
			discoveredMembers.put(address, member);
			members.postValue(new ArrayList<>(discoveredMembers.values()));
		}
	}

	private void updateMemberRole(BluetoothDevice device, AJN_Role role) {
		synchronized (membersLock) {
			DiscoveredMember current = discoveredMembers.get(device.getAddress());
			if (current != null) {
				discoveredMembers.put(device.getAddress(),
						new DiscoveredMember(device, current.getEphemeralToken(), role));
				members.postValue(new ArrayList<>(discoveredMembers.values()));
			}
		}
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	private void startIncomingListener(BluetoothAdapter adapter) throws IOException {
		if (!running || !hasConnectPermission()) return;
		BluetoothServerSocket server =
				adapter.listenUsingInsecureRfcommWithServiceRecord(
						"AJN Discovery", AJN_SERVICE_UUID);
		serverSocket = server;
		if (!running) {
			serverSocket = null;
			try {
				server.close();
			} catch (IOException e) {
				postStatus(app.getString(R.string.ajn_discover_stop_error));
			}
			return;
		}
		new Thread(() -> {
			while (running) {
				BluetoothSocket socket;
				try {
					socket = server.accept();
				} catch (IOException e) {
					if (running) postStatus(app.getString(
							R.string.ajn_discover_incoming_error));
					return;
				}
				if (!running) {
					closeSocket(socket);
					return;
				}
				if (!connectionBusy.compareAndSet(false, true)) {
					closeSocket(socket);
					continue;
				}
				activeSocket = socket;
				try {
					handleIncomingConnection(socket);
				} finally {
					activeSocket = null;
					connectionBusy.set(false);
				}
			}
		}, "AjnDiscoveryListener").start();
	}

	private void handleIncomingConnection(BluetoothSocket socket) {
		AJN_DiscoveryProtocolHandler protocol =
				new AJN_DiscoveryProtocolHandler(crypto, roleProofManager);
		try {
			LocalAuthor localAuthor = identityManager.getLocalAuthor();
			AJN_Role localRole = scoreManager.getAjnAuthor(localAuthor).getRole();
			if (!protocol.performHandshake(socket.getInputStream(),
					socket.getOutputStream(), false)) return;
			if (!protocol.exchangeAndVerifyRoleProof(socket.getInputStream(),
					socket.getOutputStream(), localRole, localAuthorKeyPair(localAuthor),
					new ProtocolCallbacks(socket.getRemoteDevice()))) return;

			RequestListener listener =
					new RequestListener(socket.getRemoteDevice());
			protocol.receiveContactRequest(socket.getInputStream(), listener);
			PendingDecision decision = listener.decision;
			pendingDecision = decision;
			postStatus(app.getString(R.string.ajn_discover_request_pending));
			if (!decision.latch.await(INCOMING_REQUEST_TIMEOUT_MS,
					TimeUnit.MILLISECONDS)) {
				postStatus(app.getString(R.string.ajn_discover_request_timeout));
				return;
			}
			if (!running) return;
			protocol.sendContactResponse(socket.getOutputStream(), decision.accepted);
			incomingRequest.postValue(null);
			pendingDecision = null;
			if (decision.accepted) performContactExchange(protocol, socket);
			else postStatus(app.getString(R.string.ajn_discover_rejected));
		} catch (DbException e) {
			postStatus(app.getString(R.string.ajn_discover_identity_error));
		} catch (IOException e) {
			if (running) postStatus(app.getString(
					R.string.ajn_discover_connection_interrupted));
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			postStatus(app.getString(R.string.ajn_discover_connection_interrupted));
		} finally {
			try {
				protocol.closeTextReader();
				socket.close();
			} catch (IOException e) {
				postStatus(app.getString(R.string.ajn_discover_protocol_close_error));
			}
		}
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	private void connectAndRequest(DiscoveredMember member) {
		if (!connectionBusy.compareAndSet(false, true)) {
			postStatus(app.getString(R.string.ajn_discover_busy));
			return;
		}
		BluetoothSocket socket = null;
		AJN_DiscoveryProtocolHandler protocol =
				new AJN_DiscoveryProtocolHandler(crypto, roleProofManager);
		try {
			if (!hasConnectPermission())
				throw new IOException(app.getString(
						R.string.ajn_discover_connect_permission));
			socket = member.getDevice()
					.createInsecureRfcommSocketToServiceRecord(AJN_SERVICE_UUID);
			activeSocket = socket;
			socket.connect();
			LocalAuthor localAuthor = identityManager.getLocalAuthor();
			AJN_Role localRole = scoreManager.getAjnAuthor(localAuthor).getRole();
			if (!protocol.performHandshake(socket.getInputStream(),
					socket.getOutputStream(), true)) {
				throw new IOException(app.getString(
						R.string.ajn_discover_handshake_failed));
			}
			if (!protocol.exchangeAndVerifyRoleProof(socket.getInputStream(),
					socket.getOutputStream(), localRole, localAuthorKeyPair(localAuthor),
					new ProtocolCallbacks(member.getDevice()))) {
				throw new IOException(app.getString(R.string.ajn_discover_proof_failed));
			}
			protocol.sendContactRequest(socket.getOutputStream(), localAuthor.getName(),
					app.getString(R.string.ajn_discover_request_message));
			postStatus(app.getString(R.string.ajn_discover_waiting_response));
			if (protocol.receiveContactResponse(socket.getInputStream(),
					new ProtocolCallbacks(member.getDevice()))) {
				performContactExchange(protocol, socket);
			} else {
				postStatus(app.getString(R.string.ajn_discover_rejected));
			}
		} catch (DbException e) {
			postStatus(app.getString(R.string.ajn_discover_identity_error));
		} catch (IOException e) {
			postStatus(app.getString(R.string.ajn_discover_request_failed,
					e.getMessage()));
		} finally {
			activeSocket = null;
			connectionBusy.set(false);
			try {
				protocol.closeTextReader();
				if (socket != null) socket.close();
			} catch (IOException e) {
				postStatus(app.getString(R.string.ajn_discover_protocol_close_error));
			}
		}
	}

	private void performContactExchange(AJN_DiscoveryProtocolHandler protocol,
			BluetoothSocket socket) {
		try {
			Contact contact = keyAgreementBridge.performContactExchange(
					socket.getInputStream(), socket.getOutputStream(),
					protocol.getAgreementSession());
			postStatus(app.getString(R.string.ajn_discover_contact_added,
					contact.getAuthor().getName()));
		} catch (IOException | DbException e) {
			postStatus(app.getString(R.string.ajn_discover_exchange_failed,
					e.getMessage()));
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

	private void closeSocket(BluetoothSocket socket) {
		try {
			socket.close();
		} catch (IOException e) {
			postStatus(app.getString(R.string.ajn_discover_socket_error));
		}
	}

	@Override
	protected void onCleared() {
		stopDiscovery(app.getString(R.string.ajn_discover_stopped));
	}

	public static final class DiscoveredMember {
		private final BluetoothDevice device;
		private final byte[] ephemeralToken;
		@Nullable
		private final AJN_Role role;

		private DiscoveredMember(BluetoothDevice device, byte[] ephemeralToken,
				@Nullable AJN_Role role) {
			this.device = device;
			this.ephemeralToken = ephemeralToken.clone();
			this.role = role;
		}

		public BluetoothDevice getDevice() {
			return device;
		}

		public byte[] getEphemeralToken() {
			return ephemeralToken.clone();
		}

		@Nullable
		public AJN_Role getRole() {
			return role;
		}

	}

	public static final class IncomingRequest {
		@Nullable
		private final AJN_Role role;
		private final String alias;
		private final String message;
		private final boolean communityVerified;

		private IncomingRequest(@Nullable AJN_Role role, String alias,
				String message, boolean communityVerified) {
			this.role = role;
			this.alias = alias;
			this.message = message;
			this.communityVerified = communityVerified;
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
		private final BluetoothDevice device;
		private final PendingDecision decision = new PendingDecision();
		@Nullable
		private AJN_Role role;

		private RequestListener(BluetoothDevice device) {
			this.device = device;
		}

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus verificationStatus) {
			this.role = role;
			updateMemberRole(device, role);
		}

		@Override
		public void onContactRequestReceived(String alias, String message) {
			incomingRequest.postValue(new IncomingRequest(role, alias, message, false));
		}

		@Override
		public void onContactResponseReceived(boolean accepted) { }

		@Override
		public void onError(String message) {
			postStatus(message);
		}
	}

	private final class ProtocolCallbacks
			implements AJN_DiscoveryProtocolHandler.ProtocolListener {
		private final BluetoothDevice device;

		private ProtocolCallbacks(BluetoothDevice device) {
			this.device = device;
		}

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus verificationStatus) {
			updateMemberRole(device, role);
			postStatus(app.getString(R.string.ajn_discover_role_status,
					role.name()));
		}

		@Override
		public void onContactRequestReceived(String alias, String message) { }

		@Override
		public void onContactResponseReceived(boolean accepted) { }

		@Override
		public void onError(String message) {
			postStatus(message);
		}
	}

	private static final class PendingDecision {
		private final CountDownLatch latch = new CountDownLatch(1);
		private volatile boolean accepted;
	}

}
