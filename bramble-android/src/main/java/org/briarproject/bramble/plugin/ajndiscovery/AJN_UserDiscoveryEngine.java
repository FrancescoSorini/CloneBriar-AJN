package org.briarproject.bramble.plugin.ajndiscovery;

import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import javax.annotation.Nullable;

/**
 * Astrazione del motore di discovery di nodi vicini per il protocollo AJN.
 * supporta motori di ricerca BLE, Wi-Fi Direct o altri trasporti.
 */
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public interface AJN_UserDiscoveryEngine {

	interface DiscoveryCallback {
		void onDiscoveredPeer(DiscoveredPeer peer);
		void onDiscoveryError(int errorCode);
	}

	interface AdvertisingResult {
		void onStarted();
		void onFailed(int errorCode);
	}

	void startAdvertising(byte[] ephemeralToken, @Nullable AdvertisingResult result);

	void startDiscovery(DiscoveryCallback callback);

	void stopDiscovery();
}
