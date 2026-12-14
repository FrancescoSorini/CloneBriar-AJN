package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import android.annotation.SuppressLint;
import android.app.Application;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.AdvertiseCallback;
import android.bluetooth.le.AdvertiseData;
import android.bluetooth.le.AdvertiseSettings;
import android.bluetooth.le.BluetoothLeAdvertiser;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.ParcelUuid;

import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.UUID;
import java.util.logging.Logger;

import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;

import static android.Manifest.permission.BLUETOOTH_ADVERTISE;
import static android.Manifest.permission.BLUETOOTH_SCAN;
import static android.bluetooth.le.AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY;
import org.briarproject.bramble.plugin.ajndiscovery.AJN_UserDiscoveryEngine;
import org.briarproject.bramble.plugin.ajndiscovery.DiscoveredPeer;

import static android.bluetooth.le.AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM;
import static android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static android.os.Build.VERSION.SDK_INT;
import static java.util.logging.Level.WARNING;
import static java.util.logging.Logger.getLogger;

/**
 * Gestisce l'Advertising e lo Scanning BLE nativo Android per la scoperta di nodi AJN.
 * [FASE 1] e [FASE 2]
 */
@Singleton
@MethodsNotNullByDefault
@ParametersNotNullByDefault
@SuppressLint("MissingPermission")
public class AJN_BrambleBLEDiscoveryEngine implements AJN_UserDiscoveryEngine {

	private static final Logger LOG = getLogger(AJN_BrambleBLEDiscoveryEngine.class.getName());

	// Service UUID dedicato ad AJN per il discovery BLE
	public static final UUID AJN_SERVICE_UUID =
			UUID.fromString("4f616a6e-0000-1000-8000-00805f9b34fb");
	public static final ParcelUuid AJN_PARCEL_UUID = new ParcelUuid(AJN_SERVICE_UUID);

	public static final byte PROTOCOL_VERSION = 0x02;

	private final Application app;
	@Nullable
	private final BluetoothAdapter bluetoothAdapter;

	@Nullable
	private BluetoothLeAdvertiser advertiser;
	@Nullable
	private BluetoothLeScanner scanner;

	@Nullable
	private AdvertiseCallback advertiseCallback;
	@Nullable
	private ScanCallback scanCallback;

	public interface DiscoveryCallback {
		void onDiscoveredDevice(BluetoothDevice device, byte[] ephemeralToken);
		void onDiscoveryError(int errorCode);
	}

	public interface AdvertisingResult {
		void onStarted();
		void onFailed(int errorCode);
	}

	@Inject
	public AJN_BrambleBLEDiscoveryEngine(Application app) {
		this.app = app;
		BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
		this.bluetoothAdapter = (bm != null) ? bm.getAdapter() : null;
	}

	private boolean hasBtAdvertisePermission() {
		return SDK_INT < 31 || app.checkPermission(BLUETOOTH_ADVERTISE, android.os.Process.myPid(), android.os.Process.myUid()) == PERMISSION_GRANTED;
	}

	private boolean hasBtScanPermission() {
		return SDK_INT < 31 || app.checkPermission(BLUETOOTH_SCAN, android.os.Process.myPid(), android.os.Process.myUid()) == PERMISSION_GRANTED;
	}

	/**
	 * Avvia l'advertising BLE trasmettendo la versione del protocollo ed il token ephemeral.
	 */
	public synchronized void startAdvertising(byte[] ephemeralToken) {
		startAdvertising(ephemeralToken, (AdvertisingResult) null);
	}

	@Override
	public synchronized void startAdvertising(byte[] ephemeralToken,
			@Nullable AJN_UserDiscoveryEngine.AdvertisingResult result) {
		AdvertisingResult adapterResult = (result == null) ? null : new AdvertisingResult() {
			@Override
			public void onStarted() {
				result.onStarted();
			}

			@Override
			public void onFailed(int errorCode) {
				result.onFailed(errorCode);
			}
		};
		startAdvertising(ephemeralToken, adapterResult);
	}

	public synchronized void startAdvertising(byte[] ephemeralToken,
			@Nullable AdvertisingResult result) {
		if (!hasBtAdvertisePermission() || bluetoothAdapter == null || !bluetoothAdapter.isEnabled()) {
			LOG.warning("Permessi mancanti o Bluetooth disattivato: impossibile avviare Advertising BLE");
			if (result != null) result.onFailed(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR);
			return;
		}

		advertiser = bluetoothAdapter.getBluetoothLeAdvertiser();
		if (advertiser == null) {
			LOG.warning("BluetoothLeAdvertiser non supportato su questo dispositivo");
			if (result != null) result.onFailed(AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED);
			return;
		}

		AdvertiseSettings settings = new AdvertiseSettings.Builder()
				.setAdvertiseMode(ADVERTISE_MODE_LOW_LATENCY)
				.setTxPowerLevel(ADVERTISE_TX_POWER_MEDIUM)
				.setConnectable(true)
				.build();

		// Costruisce il payload: [Versione (1 byte)][Token Ephemeral (7 byte)]
		ByteBuffer payload = ByteBuffer.allocate(1 + ephemeralToken.length);
		payload.put(PROTOCOL_VERSION);
		payload.put(ephemeralToken);

		AdvertiseData data = new AdvertiseData.Builder()
				.addServiceUuid(AJN_PARCEL_UUID)
				.addServiceData(AJN_PARCEL_UUID, payload.array())
				.setIncludeDeviceName(false) // Non trasmette il nome per privacy
				.build();

		advertiseCallback = new AdvertiseCallback() {
			@Override
			public void onStartSuccess(AdvertiseSettings settingsInEffect) {
				LOG.info("BLE Advertising avviato con successo");
				if (result != null) result.onStarted();
			}

			@Override
			public void onStartFailure(int errorCode) {
				LOG.warning("Fallimento avvio BLE Advertising, codice errore: " + errorCode);
				if (result != null) result.onFailed(errorCode);
			}
		};

		advertiser.startAdvertising(settings, data, advertiseCallback);
	}

	/**
	 * Avvia lo scanning BLE filtrando unicamente per l'UUID di servizio AJN.
	 */
	public synchronized void startScanning(DiscoveryCallback callback) {
		if (!hasBtScanPermission() || bluetoothAdapter == null || !bluetoothAdapter.isEnabled()) {
			LOG.warning("Permessi mancanti o Bluetooth disattivato: impossibile avviare Scan BLE");
			callback.onDiscoveryError(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
			return;
		}

		scanner = bluetoothAdapter.getBluetoothLeScanner();
		if (scanner == null) {
			LOG.warning("BluetoothLeScanner non disponibile");
			callback.onDiscoveryError(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
			return;
		}

		ScanFilter filter = new ScanFilter.Builder()
				.setServiceUuid(AJN_PARCEL_UUID)
				.build();

		ScanSettings settings = new ScanSettings.Builder()
				.setScanMode(SCAN_MODE_LOW_LATENCY)
				.build();

		scanCallback = new ScanCallback() {
			@Override
			public void onScanResult(int callbackType, ScanResult result) {
				if (result.getScanRecord() == null) return;

				byte[] serviceData = result.getScanRecord().getServiceData(AJN_PARCEL_UUID);
				if (serviceData != null && serviceData.length >= 8) {
					byte version = serviceData[0];
					if (version == PROTOCOL_VERSION) {
						byte[] token = new byte[7];
						System.arraycopy(serviceData, 1, token, 0, 7);
						callback.onDiscoveredDevice(result.getDevice(), token);
					}
				}
			}

			@Override
			public void onScanFailed(int errorCode) {
				LOG.warning("Errore durante lo scan BLE: " + errorCode);
				callback.onDiscoveryError(errorCode);
			}
		};

		scanner.startScan(Collections.singletonList(filter), settings, scanCallback);
		LOG.info("BLE Scanning avviato con successo per AJN Service UUID");
	}

	/**
	 * Interrompe l'advertising e lo scanning rilasciando le risorse hardware.
	 */
	public synchronized void stop() {
		if (advertiser != null && advertiseCallback != null) {
			try {
				advertiser.stopAdvertising(advertiseCallback);
			} catch (SecurityException e) {
				LOG.log(WARNING, "Cannot stop BLE advertising", e);
			} finally {
				advertiseCallback = null;
			}
		}
		if (scanner != null && scanCallback != null) {
			try {
				scanner.stopScan(scanCallback);
			} catch (SecurityException e) {
				LOG.log(WARNING, "Cannot stop BLE scan", e);
			} finally {
				scanCallback = null;
			}
		}
		LOG.info("BrambleBleDiscoveryEngine arrestato");
	}

	@Override
	public synchronized void startDiscovery(AJN_UserDiscoveryEngine.DiscoveryCallback callback) {
		startScanning(new DiscoveryCallback() {
			@Override
			public void onDiscoveredDevice(BluetoothDevice device, byte[] ephemeralToken) {
				callback.onDiscoveredPeer(new DiscoveredPeer(device, ephemeralToken));
			}

			@Override
			public void onDiscoveryError(int errorCode) {
				callback.onDiscoveryError(errorCode);
			}
		});
	}

	@Override
	public synchronized void stopDiscovery() {
		stop();
	}
}
