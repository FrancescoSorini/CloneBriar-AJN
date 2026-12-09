package org.briarproject.briar.android.contact.ajndiscover;

import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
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
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_GattTransport;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_GattTransport.Session;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_KeyAgreementBridge;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager;
import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_RoleProofManager.RoleVerificationStatus;
import org.briarproject.briar.R;
import org.briarproject.briar.api.identity.AJN_ScoreManager;
import org.briarproject.nullsafety.NotNullByDefault;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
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

import androidx.annotation.RequiresPermission;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import static android.Manifest.permission.BLUETOOTH_CONNECT;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.os.Build.VERSION.SDK_INT;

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
	private Session activeSession;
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
		status.setValue(app.getString(R.string.ajn_discover_starting));

		ioExecutor.execute(() -> {
			try {
				LocalAuthor localAuthor = identityManager.getLocalAuthor();
				byte[] keyBytes = crypto.hash(TOKEN_KEY_LABEL,
						localAuthor.getPrivateKey().getEncoded());
				SecretKey tokenKey = new SecretKey(keyBytes);
				startIncomingListener(generation);
				synchronized (sessionLock) {
					if (!isCurrentSession(generation)) return;
					discoveryEngine.startAdvertising(
							tokenGenerator.generateCurrentToken(tokenKey),
							new AJN_BrambleBLEDiscoveryEngine.AdvertisingResult() {
								@Override
								public void onStarted() {
									if (isCurrentSession(generation)) {
										log("Advertising BLE avviato");
										postStatus(app.getString(R.string.ajn_discover_active));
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
					discoveryEngine.startScanning(
						new AJN_BrambleBLEDiscoveryEngine.DiscoveryCallback() {
							@Override
							public void onDiscoveredDevice(BluetoothDevice device,
									byte[] ephemeralToken) {
								if (isCurrentSession(generation))
									addDiscoveredDevice(device, ephemeralToken);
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

	public void stopDiscovery() {
		stopDiscovery(app.getString(R.string.ajn_discover_stopped));
	}

	private void stopDiscovery(String finalStatus) {
		stopDiscovery(finalStatus, null);
	}

	private void stopDiscovery(String finalStatus, @Nullable Long expectedGeneration) {
		AJN_GattTransport.Server server;
		Session session;
		PendingDecision decision;
		synchronized (sessionLock) {
			if (expectedGeneration != null && (!running ||
					sessionGeneration != expectedGeneration)) return;
			running = false;
			sessionGeneration++;
			mainHandler.removeCallbacks(stopSession);
			server = gattServer;
			gattServer = null;
			session = activeSession;
			activeSession = null;
			decision = pendingDecision;
			pendingDecision = null;
			connectionBusy.set(false);
			discoveryEngine.stop();
		}
		if (session != null) session.close();
		if (server != null) server.close();
		if (decision != null) decision.latch.countDown();
		incomingRequest.postValue(null);
		isLoading.postValue(false);
		postStatus(finalStatus);
	}

	@RequiresPermission(BLUETOOTH_CONNECT)
	public void sendContactRequest(DiscoveredMember member) {
		if (!running) {
			status.setValue(app.getString(R.string.ajn_discover_start_before_request));
			return;
		}
		long generation;
		synchronized (sessionLock) {
			generation = sessionGeneration;
		}
		ioExecutor.execute(() -> connectAndRequest(member, generation));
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
			ioExecutor.execute(() -> handleIncomingConnection(session, generation));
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

	private void handleIncomingConnection(Session session, long generation) {
		log("Connessione GATT in ingresso");
		AJN_DiscoveryProtocolHandler protocol = null;
		PendingDecision decision = null;
		boolean completed = false;
		try {
			protocol = new AJN_DiscoveryProtocolHandler(crypto, roleProofManager);
			LocalAuthor localAuthor = identityManager.getLocalAuthor();
			AJN_Role localRole = scoreManager.getAjnAuthor(localAuthor).getRole();
			RequestListener listener = new RequestListener(session.getDevice(), generation);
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
				log("Chiusura GATT incompleta: " + e.getMessage());
			} finally {
				session.close();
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
		log("=== AVVIO RICHIESTA CONTATTO GATT ===");
		AJN_DiscoveryProtocolHandler protocol = null;
		boolean completed = false;
		try {
			protocol = new AJN_DiscoveryProtocolHandler(crypto, roleProofManager);
			if (!hasConnectPermission())
				throw new IOException(app.getString(
						R.string.ajn_discover_connect_permission));
			session.connect();
			log("Connessione GATT pronta");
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
					new ProtocolCallbacks(member.getDevice(), generation))) {
				throw new IOException(app.getString(R.string.ajn_discover_proof_failed));
			}
			log("[FASE 4] Firma valida; ruolo autodichiarato. [FASE 5] Invio richiesta...");
			protocol.sendContactRequest(session.getOutputStream(), localAuthor.getName(),
					app.getString(R.string.ajn_discover_request_message));
			postStatus(app.getString(R.string.ajn_discover_waiting_response));
			log("[FASE 5] In attesa della risposta dal destinatario...");
			if (protocol.receiveContactResponse(session.getInputStream(),
					new ProtocolCallbacks(member.getDevice(), generation))) {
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
				log("Chiusura GATT incompleta: " + e.getMessage());
			} finally {
				session.close();
				releaseConnection(session, generation);
			}
		}
	}

	private boolean performContactExchange(AJN_DiscoveryProtocolHandler protocol,
			Session session, long generation) {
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

	private void releaseConnection(Session session, long generation) {
		synchronized (sessionLock) {
			if (isCurrentSession(generation) && activeSession == session) {
				activeSession = null;
				connectionBusy.set(false);
				isLoading.postValue(false);
			}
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
		private final BluetoothDevice device;
		private final long generation;
		private final PendingDecision decision = new PendingDecision();
		@Nullable
		private AJN_Role role;

		private RequestListener(BluetoothDevice device, long generation) {
			this.device = device;
			this.generation = generation;
		}

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus verificationStatus) {
			this.role = role;
			if (isCurrentSession(generation)) updateMemberRole(device, role);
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
		private final BluetoothDevice device;
		private final long generation;

		private ProtocolCallbacks(BluetoothDevice device, long generation) {
			this.device = device;
			this.generation = generation;
		}

		@Override
		public void onRoleVerified(AJN_Role role, byte[] author, byte[] agreement,
				RoleVerificationStatus verificationStatus) {
			if (isCurrentSession(generation)) {
				updateMemberRole(device, role);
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
