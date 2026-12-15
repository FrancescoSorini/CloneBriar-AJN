package org.briarproject.bramble.plugin.wifidirect.ajndiscovery;

import android.annotation.SuppressLint;
import android.app.Application;
import android.content.Context;
import android.net.wifi.p2p.WifiP2pManager;
import android.net.wifi.p2p.WifiP2pManager.ActionListener;
import android.net.wifi.p2p.WifiP2pManager.Channel;
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo;
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest;

import org.briarproject.bramble.plugin.ajndiscovery.AJN_UserDiscoveryEngine;
import org.briarproject.bramble.plugin.ajndiscovery.DiscoveredPeer;
import org.briarproject.bramble.util.StringUtils;
import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.util.HashMap;
import java.util.Map;
import java.util.logging.Logger;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;

import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.os.Build.VERSION.SDK_INT;
import static java.util.logging.Logger.getLogger;

/**
 * Gestisce l'Advertising e lo Scanning per la scoperta di nodi AJN tramite
 * Wi-Fi Direct (Wi-Fi P2P DNS-SD).
 */
@Singleton
@MethodsNotNullByDefault
@ParametersNotNullByDefault
@SuppressLint("MissingPermission")
public class AJN_WifiDirectDiscoveryEngine implements AJN_UserDiscoveryEngine {

	private static final Logger LOG = getLogger(AJN_WifiDirectDiscoveryEngine.class.getName());

	public static final String SERVICE_NAME = "ajn_discovery";
	public static final String SERVICE_TYPE = "_briar_ajn._tcp";
	public static final String PROTOCOL_VERSION = "02";
	public static final int ERROR_WIFI_P2P_UNAVAILABLE = -1;
	public static final int ERROR_PERMISSION_DENIED = -2;

	private final Application app;
	@Nullable
	private final WifiP2pManager wifiP2pManager;

	// Owned by this singleton and reused across discovery restarts.
	@Nullable
	private Channel channel;
	@Nullable
	private WifiP2pDnsSdServiceInfo serviceInfo;
	@Nullable
	private WifiP2pDnsSdServiceRequest serviceRequest;
	private volatile long generation;

	@Inject
	public AJN_WifiDirectDiscoveryEngine(Application app) {
		this.app = app;
		this.wifiP2pManager = (WifiP2pManager) app.getSystemService(Context.WIFI_P2P_SERVICE);
	}

	private boolean hasRequiredPermissions() {
		if (SDK_INT < 23) return true;
		if (SDK_INT >= 33) {
			return app.checkPermission("android.permission.NEARBY_WIFI_DEVICES",
					android.os.Process.myPid(), android.os.Process.myUid()) == PERMISSION_GRANTED;
		}
		return app.checkPermission(ACCESS_FINE_LOCATION,
				android.os.Process.myPid(), android.os.Process.myUid()) == PERMISSION_GRANTED;
	}

	@Nullable
	private synchronized Channel ensureChannel() {
		if (channel == null && wifiP2pManager != null) {
			channel = wifiP2pManager.initialize(app, app.getMainLooper(), null);
		}
		return channel;
	}

	/**
	 * Registra e avvia l'annuncio DNS-SD per pubblicare la versione e il token effimero localmente.
	 */
	@Override
	public synchronized void startAdvertising(byte[] ephemeralToken,
			@Nullable AdvertisingResult result) {
		final long currentGeneration = generation;
		if (!hasRequiredPermissions()) {
			LOG.warning("Permessi mancanti per il Wi-Fi Direct DNS-SD advertising");
			if (result != null) result.onFailed(ERROR_PERMISSION_DENIED);
			return;
		}

		if (wifiP2pManager == null) {
			LOG.warning("WifiP2pManager non disponibile su questo dispositivo");
			if (result != null) result.onFailed(ERROR_WIFI_P2P_UNAVAILABLE);
			return;
		}

		Channel p2pChannel = ensureChannel();
		if (p2pChannel == null) {
			LOG.warning("Impossibile inizializzare il canale Wi-Fi P2P");
			if (result != null) result.onFailed(ERROR_WIFI_P2P_UNAVAILABLE);
			return;
		}

		// Rimuove eventuali registrazioni di servizi precedenti
		if (serviceInfo != null) {
			wifiP2pManager.removeLocalService(p2pChannel, serviceInfo, null);
			serviceInfo = null;
		}

		Map<String, String> txtRecord = new HashMap<>();
		txtRecord.put("v", PROTOCOL_VERSION);
		txtRecord.put("t", StringUtils.toHexString(ephemeralToken));

		serviceInfo = WifiP2pDnsSdServiceInfo.newInstance(SERVICE_NAME, SERVICE_TYPE, txtRecord);

		wifiP2pManager.addLocalService(p2pChannel, serviceInfo, new ActionListener() {
			@Override
			public void onSuccess() {
				if (generation != currentGeneration) return;
				LOG.info("Wi-Fi Direct DNS-SD Local Service registrato con successo");
				if (result != null) result.onStarted();
			}

			@Override
			public void onFailure(int reason) {
				if (generation != currentGeneration) return;
				LOG.warning("Errore durante la registrazione del servizio DNS-SD: " + reason);
				if (result != null) result.onFailed(reason);
			}
		});
	}

	/**
	 * Avvia la scansione dei servizi Wi-Fi Direct DNS-SD per trovare i nodi vicini.
	 */
	@Override
	public synchronized void startDiscovery(DiscoveryCallback callback) {
		final long currentGeneration = generation;
		if (!hasRequiredPermissions()) {
			LOG.warning("Permessi mancanti per la scansione Wi-Fi Direct DNS-SD");
			callback.onDiscoveryError(ERROR_PERMISSION_DENIED);
			return;
		}

		if (wifiP2pManager == null) {
			LOG.warning("WifiP2pManager non disponibile su questo dispositivo");
			callback.onDiscoveryError(ERROR_WIFI_P2P_UNAVAILABLE);
			return;
		}

		Channel p2pChannel = ensureChannel();
		if (p2pChannel == null) {
			LOG.warning("Impossibile inizializzare il canale Wi-Fi P2P");
			callback.onDiscoveryError(ERROR_WIFI_P2P_UNAVAILABLE);
			return;
		}

		// Imposta il listener per i record TXT delle risposte DNS-SD
		wifiP2pManager.setDnsSdResponseListeners(p2pChannel,
				(instanceName, registrationType, srcDevice) -> {
					// Listener per l'istanza del servizio (non necessita azioni se si usa TXT listener)
				},
				(fullDomainName, txtRecordMap, srcDevice) -> {
					if (generation != currentGeneration) return;
					if (!isDiscoveryDomain(fullDomainName)) return;
					byte[] token = parseTxtRecordToken(txtRecordMap);
					if (token != null) {
						LOG.info("Dispositivo Wi-Fi Direct scoperto: " + srcDevice.deviceName
								+ " [" + srcDevice.deviceAddress + "]");
						callback.onDiscoveredPeer(new DiscoveredPeer(srcDevice, token));
					}

				});

		// Prepara la richiesta di ricerca servizi
		if (serviceRequest != null) {
			wifiP2pManager.removeServiceRequest(p2pChannel, serviceRequest, null);
		}
		serviceRequest = WifiP2pDnsSdServiceRequest.newInstance();

		wifiP2pManager.addServiceRequest(p2pChannel, serviceRequest, new ActionListener() {
			@Override
			public void onSuccess() {
				if (generation != currentGeneration) return;
				wifiP2pManager.discoverServices(p2pChannel, new ActionListener() {
					@Override
					public void onSuccess() {
						if (generation != currentGeneration) return;
						LOG.info("scansione servizi Wi-Fi Direct DNS-SD avviata");
					}

					@Override
					public void onFailure(int reason) {
						if (generation != currentGeneration) return;
						LOG.warning("Errore in discoverServices: " + reason);
						callback.onDiscoveryError(reason);
					}
				});
			}

			@Override
			public void onFailure(int reason) {
				if (generation != currentGeneration) return;
				LOG.warning("Errore in addServiceRequest: " + reason);
				callback.onDiscoveryError(reason);
			}
		});
	}

	/**
	 * Interrompe l'annuncio e la ricerca di servizi Wi-Fi Direct DNS-SD.
	 */
	@Override
	public synchronized void stopDiscovery() {
		generation++;
		if (wifiP2pManager != null && channel != null) {
			if (serviceInfo != null) {
				wifiP2pManager.removeLocalService(channel, serviceInfo, null);
				serviceInfo = null;
			}
			if (serviceRequest != null) {
				wifiP2pManager.removeServiceRequest(channel, serviceRequest, null);
				serviceRequest = null;
			}
			wifiP2pManager.stopPeerDiscovery(channel, null);
		}
		LOG.info("AJN_WifiDirectDiscoveryEngine arrestato");
	}

	static boolean isDiscoveryDomain(@Nullable String domain) {
		String expected = SERVICE_NAME + "." + SERVICE_TYPE + ".local";
		return domain != null && (expected.equalsIgnoreCase(domain)
				|| (expected + ".").equalsIgnoreCase(domain));
	}

	/**
	 * Estrae e valida il token effimero dai record TXT DNS-SD ricevuti.
	 */
	@Nullable
	public static byte[] parseTxtRecordToken(@Nullable Map<String, String> txtRecordMap) {
		if (txtRecordMap == null) return null;
		String version = txtRecordMap.get("v");
		String tokenHex = txtRecordMap.get("t");
		if (PROTOCOL_VERSION.equals(version) && tokenHex != null && tokenHex.length() == 14) {
			try {
				return StringUtils.fromHexString(tokenHex);
			} catch (Exception ignored) {
				return null;
			}
		}
		return null;
	}
}
