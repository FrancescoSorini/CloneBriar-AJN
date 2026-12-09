package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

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
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;

import org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine.DiscoveryCallback;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static android.content.pm.PackageManager.PERMISSION_DENIED;
import static org.briarproject.bramble.plugin.bluetooth.ajndiscovery.AJN_BrambleBLEDiscoveryEngine.AJN_PARCEL_UUID;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
public class AJN_BrambleBLEDiscoveryEngineTest {

	private final Application app = mock(Application.class);
	private final BluetoothManager manager = mock(BluetoothManager.class);
	private final BluetoothAdapter adapter = mock(BluetoothAdapter.class);
	private final BluetoothLeAdvertiser advertiser = mock(BluetoothLeAdvertiser.class);
	private final BluetoothLeScanner scanner = mock(BluetoothLeScanner.class);
	private final DiscoveryCallback callback = mock(DiscoveryCallback.class);
	private AJN_BrambleBLEDiscoveryEngine engine;

	@Before
	public void setUp() {
		when(app.getSystemService(Context.BLUETOOTH_SERVICE)).thenReturn(manager);
		when(manager.getAdapter()).thenReturn(adapter);
		when(adapter.isEnabled()).thenReturn(true);
		when(adapter.getBluetoothLeAdvertiser()).thenReturn(advertiser);
		when(adapter.getBluetoothLeScanner()).thenReturn(scanner);
		engine = new AJN_BrambleBLEDiscoveryEngine(app);
	}

	// Verifica UUID, versione, token e assenza del nome nel payload pubblicizzato.
	@Test
	public void testAdvertisingPayload() {
		byte[] token = {1, 2, 3, 4, 5, 6, 7};
		engine.startAdvertising(token);
		ArgumentCaptor<AdvertiseData> data = ArgumentCaptor.forClass(AdvertiseData.class);
		ArgumentCaptor<AdvertiseSettings> settings =
				ArgumentCaptor.forClass(AdvertiseSettings.class);
		verify(advertiser).startAdvertising(settings.capture(), data.capture(),
				any(AdvertiseCallback.class));
		assertEquals(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY,
				settings.getValue().getMode());
		assertEquals(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM,
				settings.getValue().getTxPowerLevel());
		assertEquals(true, settings.getValue().isConnectable());
		assertEquals(AJN_PARCEL_UUID, data.getValue().getServiceUuids().get(0));
		assertArrayEquals(new byte[] {2, 1, 2, 3, 4, 5, 6, 7},
				data.getValue().getServiceData().get(AJN_PARCEL_UUID));
		assertFalse(data.getValue().getIncludeDeviceName());
	}

	// Verifica il filtro AJN e la consegna del token estratto da un risultato valido.
	@Test
	public void testScanDeliversValidToken() {
		ScanCallback scan = startScan();
		ScanResult result = mock(ScanResult.class);
		ScanRecord record = mock(ScanRecord.class);
		BluetoothDevice device = mock(BluetoothDevice.class);
		when(result.getScanRecord()).thenReturn(record);
		when(result.getDevice()).thenReturn(device);
		when(record.getServiceData(AJN_PARCEL_UUID))
				.thenReturn(new byte[] {2, 2, 3, 4, 5, 6, 7, 8});
		scan.onScanResult(0, result);
		verify(callback).onDiscoveredDevice(eq(device),
				eq(new byte[] {2, 3, 4, 5, 6, 7, 8}));
	}

	// Verifica che record assenti, payload corti e versioni diverse siano ignorati.
	@Test
	public void testScanIgnoresInvalidPayloads() {
		ScanCallback scan = startScan();
		ScanResult result = mock(ScanResult.class);
		scan.onScanResult(0, result);
		ScanRecord record = mock(ScanRecord.class);
		when(result.getScanRecord()).thenReturn(record);
		when(record.getServiceData(AJN_PARCEL_UUID)).thenReturn(null,
				new byte[] {2, 2}, new byte[] {1, 1, 2, 3, 4, 5, 6, 7});
		scan.onScanResult(0, result);
		scan.onScanResult(0, result);
		scan.onScanResult(0, result);
		verify(callback, never()).onDiscoveredDevice(any(), any());
	}

	// Verifica la propagazione degli errori di scansione al chiamante.
	@Test
	public void testScanErrorIsReported() {
		ScanCallback scan = startScan();
		scan.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
		verify(callback).onDiscoveryError(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
	}

	@Test
	public void testAdvertisingResultIsReported() {
		AJN_BrambleBLEDiscoveryEngine.AdvertisingResult result =
				mock(AJN_BrambleBLEDiscoveryEngine.AdvertisingResult.class);
		engine.startAdvertising(new byte[7], result);
		ArgumentCaptor<AdvertiseCallback> advertising =
				ArgumentCaptor.forClass(AdvertiseCallback.class);
		verify(advertiser).startAdvertising(any(), any(), advertising.capture());
		advertising.getValue().onStartFailure(
				AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR);
		verify(result).onFailed(AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR);
	}

	// Verifica che stop interrompa entrambe le operazioni una sola volta.
	@Test
	public void testStop() {
		engine.startAdvertising(new byte[7]);
		ArgumentCaptor<AdvertiseCallback> advertising =
				ArgumentCaptor.forClass(AdvertiseCallback.class);
		verify(advertiser).startAdvertising(any(), any(), advertising.capture());
		ScanCallback scan = startScan();
		engine.stop();
		engine.stop();
		verify(advertiser, times(1)).stopAdvertising(advertising.getValue());
		verify(scanner, times(1)).stopScan(scan);
	}

	// Verifica che su Android 12 i permessi negati blocchino advertising e scan.
	@Test
	@Config(sdk = 31)
	public void testMissingPermissionsBlockDiscovery() {
		when(app.checkPermission(anyString(), anyInt(), anyInt()))
				.thenReturn(PERMISSION_DENIED);
		engine.startAdvertising(new byte[7]);
		engine.startScanning(callback);
		verify(advertiser, never()).startAdvertising(any(), any(), any());
		verify(scanner, never()).startScan(anyList(), any(ScanSettings.class),
				any(ScanCallback.class));
	}

	// Verifica che il Bluetooth disattivato impedisca l'accesso a scanner e advertiser.
	@Test
	public void testDisabledBluetoothBlocksDiscovery() {
		when(adapter.isEnabled()).thenReturn(false);
		engine.startAdvertising(new byte[7]);
		engine.startScanning(callback);
		verify(adapter, never()).getBluetoothLeAdvertiser();
		verify(adapter, never()).getBluetoothLeScanner();
	}

	// Verifica che advertiser o scanner non supportati/non disponibili gestiscano il caso in modo sicuro.
	@Test
	public void testNullAdvertiserOrScannerDoesNotCrash() {
		when(adapter.getBluetoothLeAdvertiser()).thenReturn(null);
		when(adapter.getBluetoothLeScanner()).thenReturn(null);
		engine.startAdvertising(new byte[7]);
		engine.startScanning(callback);
		engine.stop();
		verify(callback, never()).onDiscoveredDevice(any(), any());
		verify(callback).onDiscoveryError(ScanCallback.SCAN_FAILED_INTERNAL_ERROR);
	}

	private ScanCallback startScan() {
		engine.startScanning(callback);
		ArgumentCaptor<ScanSettings> settings = ArgumentCaptor.forClass(ScanSettings.class);
		ArgumentCaptor<ScanCallback> scan = ArgumentCaptor.forClass(ScanCallback.class);
		verify(scanner).startScan(argThat(filters -> filters.size() == 1
						&& AJN_PARCEL_UUID.equals(filters.get(0).getServiceUuid())),
				settings.capture(), scan.capture());
		assertEquals(ScanSettings.SCAN_MODE_LOW_LATENCY,
				settings.getValue().getScanMode());
		return scan.getValue();
	}
}
