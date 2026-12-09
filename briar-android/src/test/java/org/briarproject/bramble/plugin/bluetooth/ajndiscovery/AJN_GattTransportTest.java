package org.briarproject.bramble.plugin.bluetooth.ajndiscovery;

import android.app.Application;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattServer;
import android.bluetooth.BluetoothGattServerCallback;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static android.bluetooth.BluetoothGatt.GATT_SUCCESS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
public class AJN_GattTransportTest {

	@Test
	public void stoppingServerCancelsPendingRegistration() throws Exception {
		Context context = mock(Context.class);
		BluetoothManager manager = mock(BluetoothManager.class);
		BluetoothGattServer gattServer = mock(BluetoothGattServer.class);
		CountDownLatch adding = new CountDownLatch(1);
		when(context.getSystemService(Context.BLUETOOTH_SERVICE)).thenReturn(manager);
		when(manager.openGattServer(eq(context), any())).thenReturn(gattServer);
		when(gattServer.addService(any())).thenAnswer(invocation -> {
			adding.countDown();
			return true;
		});
		AJN_GattTransport.Server server = new AJN_GattTransport.Server(context, session -> { });
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<?> start = executor.submit(() -> { server.start(); return null; });
			assertTrue(adding.await(5, TimeUnit.SECONDS));
			server.close();
			ExecutionException e = assertThrows(ExecutionException.class,
					() -> start.get(5, TimeUnit.SECONDS));
			assertTrue(e.getCause() instanceof java.io.IOException);
		} finally {
			server.close();
			executor.shutdownNow();
		}
	}

	@Test
	public void connectsAndTransfersInBothDirections() throws Exception {
		Context context = mock(Context.class);
		BluetoothManager manager = mock(BluetoothManager.class);
		BluetoothGattServer gattServer = mock(BluetoothGattServer.class);
		BluetoothDevice device = mock(BluetoothDevice.class);
		BluetoothGatt gatt = mock(BluetoothGatt.class);
		AtomicReference<BluetoothGattServerCallback> serverCallback = new AtomicReference<>();
		AtomicReference<BluetoothGattCallback> clientCallback = new AtomicReference<>();
		AtomicReference<BluetoothGattService> service = new AtomicReference<>();
		AtomicReference<BluetoothGattCharacteristic> written = new AtomicReference<>();
		AtomicReference<BluetoothGattDescriptor> descriptor = new AtomicReference<>();
		AtomicReference<AJN_GattTransport.Session> incoming = new AtomicReference<>();
		CountDownLatch connecting = new CountDownLatch(1);

		when(context.getSystemService(Context.BLUETOOTH_SERVICE)).thenReturn(manager);
		when(manager.openGattServer(eq(context), any())).thenAnswer(invocation -> {
			serverCallback.set(invocation.getArgument(1));
			return gattServer;
		});
		when(gattServer.addService(any())).thenAnswer(invocation -> {
			service.set(invocation.getArgument(0));
			serverCallback.get().onServiceAdded(GATT_SUCCESS, service.get());
			return true;
		});
		when(device.connectGatt(eq(context), eq(false), any(), anyInt()))
				.thenAnswer(invocation -> {
					clientCallback.set(invocation.getArgument(2));
					connecting.countDown();
					return gatt;
				});
		when(gatt.discoverServices()).thenReturn(true);
		when(gatt.getService(any())).thenAnswer(invocation -> service.get());
		when(gatt.setCharacteristicNotification(any(), eq(true))).thenReturn(true);
		when(gatt.writeDescriptor(any())).thenAnswer(invocation -> {
			BluetoothGattDescriptor d = invocation.getArgument(0);
			descriptor.set(d);
			serverCallback.get().onDescriptorWriteRequest(device, 1, d,
					false, true, 0, d.getValue());
			return true;
		});
		when(gatt.writeCharacteristic(any())).thenAnswer(invocation -> {
			BluetoothGattCharacteristic c = invocation.getArgument(0);
			written.set(c);
			serverCallback.get().onCharacteristicWriteRequest(device, 2, c,
					false, true, 0, c.getValue());
			return true;
		});
		when(gattServer.sendResponse(eq(device), anyInt(), anyInt(), anyInt(), any()))
				.thenAnswer(invocation -> {
					int request = invocation.getArgument(1);
					int status = invocation.getArgument(2);
					if (request == 1)
						clientCallback.get().onDescriptorWrite(gatt, descriptor.get(), status);
					else clientCallback.get().onCharacteristicWrite(gatt, written.get(), status);
					return true;
				});
		when(gattServer.notifyCharacteristicChanged(eq(device), any(), anyBoolean()))
				.thenAnswer(invocation -> {
					BluetoothGattCharacteristic c = invocation.getArgument(1);
					clientCallback.get().onCharacteristicChanged(gatt, c);
					serverCallback.get().onNotificationSent(device, GATT_SUCCESS);
					return true;
				});

		AJN_GattTransport.Server server =
				new AJN_GattTransport.Server(context, incoming::set);
		AJN_GattTransport.Client client = new AJN_GattTransport.Client(context, device);
		ExecutorService executor = Executors.newFixedThreadPool(2);
		try {
			server.start();
			serverCallback.get().onConnectionStateChange(device, GATT_SUCCESS,
					BluetoothProfile.STATE_CONNECTED);
			Future<?> connected = executor.submit(() -> { client.connect(); return null; });
			assertTrue(connecting.await(5, TimeUnit.SECONDS));
			clientCallback.get().onConnectionStateChange(gatt, GATT_SUCCESS,
					BluetoothProfile.STATE_CONNECTED);
			clientCallback.get().onServicesDiscovered(gatt, GATT_SUCCESS);
			connected.get(5, TimeUnit.SECONDS);
			assertNotNull(incoming.get());

			client.getOutputStream().write(42);
			assertEquals(42, incoming.get().getInputStream().read());
			incoming.get().getOutputStream().write(99);
			assertEquals(99, client.getInputStream().read());
			Future<?> a = executor.submit(() -> { client.finish(); return null; });
			Future<?> b = executor.submit(() -> { incoming.get().finish(); return null; });
			a.get(5, TimeUnit.SECONDS);
			b.get(5, TimeUnit.SECONDS);
		} finally {
			client.close();
			server.close();
			executor.shutdownNow();
		}
	}
}
