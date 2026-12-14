package org.briarproject.bramble.plugin.ajndiscovery;

import android.bluetooth.BluetoothDevice;
import android.net.wifi.p2p.WifiP2pDevice;

import org.briarproject.nullsafety.MethodsNotNullByDefault;
import org.briarproject.nullsafety.ParametersNotNullByDefault;

import javax.annotation.Nullable;

/**
 * Rappresenta un dispositivo o nodo scoperto tramite un motore di user discovery (BLE o Wi-Fi Direct).
 */
@MethodsNotNullByDefault
@ParametersNotNullByDefault
public class DiscoveredPeer {

	public enum TransportType {
		BLUETOOTH_GATT,
		WIFI_DIRECT
	}

	private final TransportType transportType;
	private final String address;
	private final String name;
	private final byte[] ephemeralToken;
	@Nullable
	private final BluetoothDevice bluetoothDevice;
	@Nullable
	private final WifiP2pDevice wifiP2pDevice;

	@android.annotation.SuppressLint("MissingPermission")
	public DiscoveredPeer(BluetoothDevice bluetoothDevice, byte[] ephemeralToken) {
		this.transportType = TransportType.BLUETOOTH_GATT;
		this.bluetoothDevice = bluetoothDevice;
		this.wifiP2pDevice = null;
		this.address = bluetoothDevice.getAddress();
		String devName = null;
		try {
			devName = bluetoothDevice.getName();
		} catch (SecurityException ignored) {
		}
		this.name = (devName != null && !devName.isEmpty()) ? devName : address;
		this.ephemeralToken = ephemeralToken.clone();
	}

	public DiscoveredPeer(WifiP2pDevice wifiP2pDevice, byte[] ephemeralToken) {
		this.transportType = TransportType.WIFI_DIRECT;
		this.wifiP2pDevice = wifiP2pDevice;
		this.bluetoothDevice = null;
		this.address = wifiP2pDevice.deviceAddress;
		String devName = wifiP2pDevice.deviceName;
		this.name = (devName != null && !devName.isEmpty()) ? devName : address;
		this.ephemeralToken = ephemeralToken.clone();
	}

	public TransportType getTransportType() {
		return transportType;
	}

	public String getAddress() {
		return address;
	}

	public String getName() {
		return name;
	}

	public byte[] getEphemeralToken() {
		return ephemeralToken.clone();
	}

	@Nullable
	public BluetoothDevice getBluetoothDevice() {
		return bluetoothDevice;
	}

	@Nullable
	public WifiP2pDevice getWifiP2pDevice() {
		return wifiP2pDevice;
	}
}
